import XCTest
@testable import OtoHariCore

private let groupID = "11111111-1111-4111-8111-111111111111"
private let previewWeek = """
    {"status":"ready","set":{"short_line":"Hello","picks":[
        {"state":"open","reason":{"line":"Near The Harbour"},"album":{"title":"New","artist_name":"Band","musicbrainz_id":"\(groupID)","in_library":false,"requested":false}},
        {"state":"arrived","album":{"title":"Owned","artist_name":"Band","in_library":true,"local_id":"local"}}]}}
    """

private let seedLists = """
{"playlists":[{"id":"mix","name":"Quiet","is_owner":true},{"id":"friend","name":"Friends","is_owner":false},
    {"id":"redacted","name":"Secret","is_owner":true,"is_redacted":true},{"id":"bad","name":"Old","is_owner":1},
    {"id":"mix","name":"Duplicate","is_owner":true},{"id":"weekly","name":"Weekly","is_owner":true,"kind":"weekly_mix"}]}
"""
private let suggestedSongs = """
{"playlist_id":"mix","suggestions":{"type":"tracks","source":"local","items":[
    {"kind":"track","title":"Song","album_name":"Album","artist_name":"Band","local_album_id":"local","musicbrainz_id":"11111111-1111-4111-8111-111111111111"},
    {"kind":"track","title":"Sample","artist_name":"Band","musicbrainz_id":"22222222-2222-4222-8222-222222222222"}]}}
"""

final class DiscoveryPreviewClientTests: ClientFixture {
    func testWeeklyChecksKeepOtherShelvesAndIgnoreLateCompletions() async throws {
        let pending = #"{"status":"being_set_out","set":null}"#
        let api = try await fixture(providers, challenge, token, pending, "lost-network",
                                    #"{"status":"ready"}"#, pending, previewWeek, pending).link(name: "TV") { _ in }
        let board = try await api.homeBoard([.week, .later], headings: [.later])
        let check = try XCTUnwrap(board.previews[.week]?.weeklyRefresh)
        var waits = [UInt64]()
        let result = try await check.settled(api) { waits.append($0) }
        let page = try XCTUnwrap(result)
        XCTAssertEqual(waits, [15, 15, 15, 15])
        let fresh = board.replacingWeek(check, with: page)
        XCTAssertNotNil(fresh.previews[.later])
        XCTAssertNil(fresh.previews[.week]?.weeklyRefresh)
        XCTAssertEqual(fresh.previews[.week]?.cards.map { $0.title }, ["New", "Owned"])
        let refreshed = board.replacing(try await api.homePicks([.week]))
        let stale = refreshed.replacingWeek(check, with: page)
        XCTAssertTrue(stale.previews[.week]?.cards.isEmpty == true)
        XCTAssertNotNil(stale.previews[.week]?.weeklyRefresh)
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" && $0.url?.path == "/dn/api/v3/discover/week" })
    }

    func testWeeklyChecksRespectCancellationOfflineAndOneReadBudget() async throws {
        let p = #"{"status":"reading_history"}"#
        let api = try await fixture(providers, challenge, token, p, p, p, p, p, p, p, p, p, p, p, p).link(name: "TV") { _ in }
        let check = WeeklyRefresh()
        do {
            _ = try await check.settled(api) { _ in throw CancellationError() }
            XCTFail("A cancelled check must stop")
        } catch is CancellationError {}
        let offline = try await check.settled(api) { _ in api.policy.offlineOnly = true }
        XCTAssertNil(offline)
        XCTAssertEqual(calls.count, 3)
        api.policy.offlineOnly = false
        var waits = 0
        let timeout = try await check.settled(api) { _ in waits += 1 }
        let exhausted = try await check.settled(api) { _ in XCTFail("Exhausted checks should not restart") }
        XCTAssertNil(timeout)
        XCTAssertNil(exhausted)
        XCTAssertEqual(waits, 12)
        XCTAssertEqual(calls.count, 15)
    }

    func testWeeklyRefreshSurfacesExpiredSessionWithoutRetry() async throws {
        let api = try await fixture(providers, challenge, token, "expired-session").link(name: "TV") { _ in }
        do {
            _ = try await WeeklyRefresh().settled(api) { _ in }
            XCTFail("A revoked session must stop the refresh")
        } catch DNError.signedOut {}
        XCTAssertEqual(calls.count, 4)
    }

    func testShelfSongUsesPlayablePositionAndPreservesUnseenTail() throws {
        let a = Track(id: "a", title: "Again", artistName: "Band", albumId: "album", albumTitle: "Album")
        let b = Track(id: "b", title: "Last", artistName: "Band", albumId: "album", albumTitle: "Album")
        let rows = [Pick(a.pin, "Other"), Pick(a.pin, "Shelf"), Pick(Pin(.album, "album", "Album"), "Shelf"),
                    Pick(a.pin, "Shelf"), Pick(b.pin, "Shelf")]
        let cursor = QueueContinuation(cursor: "after", favorites: false, recent: false, source: nil)
        let selection = try XCTUnwrap(shelfSong(Array(rows.prefix(4)), at: 3, loaded: rows, next: cursor))
        XCTAssertEqual(selection.tracks.map(\.id), ["a", "a", "b"])
        XCTAssertEqual(selection.index, 1)
        XCTAssertEqual(selection.next, cursor)
        XCTAssertNil(shelfSong(rows, at: 2, loaded: rows, next: cursor))
        XCTAssertNil(shelfSong(rows, at: 3, loaded: Array(rows.dropFirst(2)), next: cursor))
    }

    func testPlayingRowFollowsRepeatedSongsAcrossAvailabilityFilters() {
        let a = Track(id: "a", title: "Again", artistName: "Band", albumId: "album", albumTitle: "Album")
        let b = Track(id: "b", title: "Last", artistName: "Band", albumId: "album", albumTitle: "Album")
        let songs = [a, b, a]
        let filtered = [a, a]
        XCTAssertEqual(songs.playingRow(in: filtered, at: 1), 2)
        XCTAssertEqual(filtered.playingRow(in: songs, at: 2), 1)
        XCTAssertEqual(filtered.playingRow(in: songs, at: 0), 0)
        XCTAssertNil(filtered.playingRow(in: songs, at: 1))
        XCTAssertNil(songs.playingRow(in: [a], at: 0))
        XCTAssertNil(songs.playingRow(in: songs, at: -1))
    }

    func testRemoteDiscoveryLoadsOnlySelectedPlaylistAndPeriod() async throws {
        let match = #"{"items":[{"id":"track","title":"Song","artist_name":"Band","album_title":"Album","album_id":"local","recording_mbid":"11111111-1111-4111-8111-111111111111"}]}"#
        let artist = #"{"items":[{"name":"Singer","in_library":true,"local_id":"a"}]}"#
        let session = try await fixture(providers, challenge, token, seedLists, suggestedSongs, match, artist)
            .link(name: "TV") { _ in }
        let home = HomeLayout(recent: false, shelves: [.forPlaylist, .byEar])
        let roots = QuickMusic.shortcuts(home)
        XCTAssertEqual(roots.prefix(2).map(\.title), ["For a playlist", "By ear"])
        let discover = try XCTUnwrap(roots.first { $0.title == "Discover" }?.folder)
        let order = DiscoverLayout(order: "playlist_discovery,charts,sound_bench")
        let menu = try await discover.load(session, layout: home, discover: order)
        let rows = try await XCTUnwrap(menu.first?.folder).load(session, layout: home)
        XCTAssertEqual(rows.map(\.title), ["For a playlist", "Charts & following", "By ear"])
        XCTAssertEqual(calls.count, 3)
        let seeds = try await XCTUnwrap(rows.first?.folder).load(session, layout: home)
        XCTAssertEqual(seeds.map(\.title), ["Quiet", "Weekly"])
        XCTAssertEqual(calls.count, 4)
        let picks = try await XCTUnwrap(seeds.first?.folder).load(session, layout: home)
        XCTAssertEqual(picks.map(\.title), ["Find library songs", "Song", "Sample"])
        XCTAssertEqual(calls.last?.url?.lastPathComponent, "playlist-suggestions")
        let tracks = try await XCTUnwrap(picks[1].folder).load(session, layout: home)
        XCTAssertEqual(tracks.first?.selection?.song.id, "track")
        let charts = try await XCTUnwrap(rows.dropFirst().first?.folder).load(session, layout: home)
        XCTAssertEqual(charts.count, 5)
        let periods = try await XCTUnwrap(charts.dropFirst().first?.folder).load(session, layout: home)
        XCTAssertEqual(periods.map(\.title), ChartPeriod.allCases.map(\.rawValue))
        XCTAssertEqual(calls.count, 6)
        let result = try await XCTUnwrap(periods.dropFirst(2).first?.folder).load(session, layout: home)
        XCTAssertEqual(result.first?.title, "Singer")
        XCTAssertTrue(calls.last?.url?.query?.contains("range=this_year") == true)
    }

    func testByEarRadioRetriesWithOnlyTheSelectedStationsLastMix() async throws {
        let songs = #"{"tracks":[{"track_id":"dawn","title":"Sunrise"},{"track_id":"dusk","title":"Sunset"}]}"#
        let first = #"{"tracks":[{"in_library":true,"local_file_id":"1","track_name":"North"}]}"#
        let second = #"{"tracks":[{"in_library":true,"local_file_id":"2","track_name":"South"}]}"#
        let session = try await fixture(providers, challenge, token, songs, first, "lost-network", second, first)
            .link(name: "TV") { _ in }
        let matches = try await session.soundMatches("seed")
        let selected = try XCTUnwrap(matches.last?.track.soundRadio)
        let other = try XCTUnwrap(matches.first?.track.soundRadio)
        XCTAssertEqual(selected.caption(.ja), "サウンドラジオ")
        var home = HomeLayout()
        let station = BrowseSource(.discover, detail: selected)
        let mix = try await station.load(session, layout: home)
        home.toggle(selected)
        home.rememberBatch(selected, songs: mix.tracks)
        let previous = mix.tracks.map(\.id)
        XCTAssertEqual(previous, ["1"])
        do {
            _ = try await station.load(session, layout: home, radioExclude: previous)
            XCTFail("Lost connection must not replace the batch")
        } catch {
            XCTAssertEqual(home.savedBatch(selected), previous)
        }
        let next = try await station.load(session, layout: home, radioExclude: previous)
        home.rememberBatch(selected, songs: next.tracks)
        XCTAssertEqual(home.savedBatch(selected), ["2"])
        XCTAssertTrue(home.savedBatch(other).isEmpty)
        _ = try await BrowseSource(.discover, detail: other).load(session, layout: home)
        let plans = try calls.suffix(4).map { try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap($0.httpBody)) as? Row) }
        XCTAssertEqual(plans.compactMap { $0["seed_id"] as? String }, ["dusk", "dusk", "dusk", "dawn"])
        XCTAssertTrue(plans.allSatisfy { $0["sound_only"] as? Bool == true })
        XCTAssertNil(plans[0]["station_tracks"])
        for plan in plans[1...2] {
            let excluded = try XCTUnwrap(plan["station_tracks"] as? [Row])
            XCTAssertEqual(excluded.compactMap { $0["local_track_id"] as? String }, previous)
        }
        XCTAssertNil(plans[3]["station_tracks"])
    }

    func testByEarRadioUsesChosenMatchAndSessionVotes() async throws {
        let matches = #"{"tracks":[{"track_id":"match","title":"Sunrise","artist_name":"Band"},{"track_id":"other","title":"Sunset","artist_name":"Band"}]}"#
        let reply = #"{"tracks":[{"in_library":false,"local_file_id":"skip"},{"in_library":1,"local_file_id":"malformed"},{"in_library":true,"local_file_id":"one","track_name":"North","duration_s":12},{"in_library":true,"local_file_id":"one"}]}"#
        let session = try await fixture(providers, challenge, token, matches, reply, reply).link(name: "TV") { _ in }
        let items = try await session.soundMatches("seed")
        let track = try XCTUnwrap(items.last?.track)
        let station = Station(radio: try XCTUnwrap(track.soundRadio))
        XCTAssertTrue(station.isSoundRadio)
        XCTAssertFalse(Station(radio: try XCTUnwrap(track.pin.libraryRadio)).isSoundRadio)
        XCTAssertFalse(Station(.trail, seed: track).isSoundRadio)
        let queue = try await station.next(session, queue: [])
        XCTAssertEqual(queue.map(\.id), ["one"])
        XCTAssertTrue(QueueSuggestions(queue).available(in: []).isEmpty)
        func request() throws -> Row {
            try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row)
        }
        let body = try request()
        XCTAssertEqual(body["mode"] as? String, "library")
        XCTAssertEqual(body["seed_type"] as? String, "track")
        XCTAssertEqual(body["seed_id"] as? String, "other")
        XCTAssertEqual(body["sound_only"] as? Bool, true)
        XCTAssertEqual(body["count"] as? Int, 15)
        let voted = station.voting("one", .more).voting("one", .less)
        XCTAssertTrue(voted.isSoundRadio)
        let noCopies = try await voted.next(session, queue: queue)
        XCTAssertTrue(noCopies.isEmpty)
        let after = try request()
        XCTAssertEqual(after["more_like"] as? [String], [])
        XCTAssertEqual(after["not_this"] as? [String], ["one"])
    }

    func testRemoteByEarRetainsSelectedSeedAndQueuesOnlyMatches() async throws {
        let matches = """
        {"tracks":[{"track_id":"now","title":"Seed"},
          {"track_id":"one","title":"One","artist_name":"Band","closeness":"very_close","shared_tags":["Pop"]},
          {"track_id":"one","title":"Duplicate"},{"track_id":"two","title":" "}]}
        """
        let favorites = #"{"items":[{"id":"fav","title":"Song","artist_name":"Band","album_title":"A","album_id":"a"}],"next":"n+1"}"#
        let finalPage = #"{"items":[{"id":"end","title":"Final song","artist_name":"Band","album_title":"A","album_id":"a"}]}"#
        let session = try await fixture(providers, challenge, token, matches, matches, favorites, finalPage, #"{"items":[]}"#)
            .link(name: "TV") { _ in }
        let home = HomeLayout(recent: false, shelves: [.byEar])
        let song = Track(id: "now", title: "Seed", artistName: "Singer", albumId: "", albumTitle: "")
        let options = try await XCTUnwrap(QuickMusic.shortcuts(home).first?.folder).load(session, layout: home, playing: song)
        XCTAssertEqual(calls.count, 3)
        let selected = try XCTUnwrap(options.first?.folder)
        let rows = try await selected.load(session, layout: home)
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/now/similar") == true)
        XCTAssertEqual(selected.completeTracks(rows).map(\.id), ["one", "two"])
        XCTAssertEqual(rows.first?.detail, "Band · Very close · Pop")
        let translated = try await selected.read(session, layout: home, language: .ja)
        XCTAssertEqual(translated.rows.first?.detail, "Band · とても近い · Pop")
        XCTAssertEqual(rows.first?.homePin?.directTrack?.id, "one")
        XCTAssertEqual(rows.last?.selection?.index, 1)
        XCTAssertEqual(rows.last?.title, "Untitled song")
        XCTAssertNil(rows.last?.homePin)
        let seeds = try await XCTUnwrap(options.dropFirst().first?.folder).load(session, layout: home)
        XCTAssertTrue(calls.last?.url?.query?.contains("favorites=true") == true)
        XCTAssertNil(seeds.first?.selection)
        let last = try await XCTUnwrap(seeds.last?.folder).load(session, layout: home)
        let query = URLComponents(url: try XCTUnwrap(calls.last?.url), resolvingAgainstBaseURL: false)
        XCTAssertEqual(query?.queryItems?.first { $0.name == "after" }?.value, "n+1")
        XCTAssertEqual(last.map(\.title), ["Final song"])
        _ = try await XCTUnwrap(options.last?.folder).load(session, layout: home)
        XCTAssertTrue(calls.last?.url?.query?.contains("sort=date_added") == true)
    }

    func testChartPeriodsAreIndependentAndRestoreOlderStyles() async throws {
        let base = "list/2/1/3/normal/show"
        var old = try XCTUnwrap(ShelfDisplay(base))
        XCTAssertEqual(old.period, .month)
        XCTAssertEqual(old.encoded, base)
        for period in ChartPeriod.allCases {
            old.period = period
            XCTAssertEqual(ShelfDisplay(old.encoded), old)
        }
        XCTAssertNil(ShelfDisplay(base + "/lifetime"))
        XCTAssertTrue(ShelfDisplay.supportsPeriod(HomeShelf.topMonth.rawValue))
        XCTAssertTrue(ShelfDisplay.supportsPeriod(DiscoverBlock.popularMonth.displayKey))
        XCTAssertFalse(ShelfDisplay.supportsPeriod(HomeShelf.week.rawValue))
        let album = #"{"items":[{"title":"One","in_library":true,"local_id":"record","requested":false}]}"#
        let api = try await fixture(providers, challenge, token, album, album, album).link(name: "TV") { _ in }
        let result = try await api.homePicks([.topMonth, .popularMonth], periods: [.topMonth: .all, .popularMonth: .year])
        XCTAssertEqual(result.previews[.topMonth]?.cards.first?.guide?.title, "Your top albums · All time")
        _ = try await api.homeBoard([.topMonth], periods: [.topMonth: .week])
        let ranges = calls.dropFirst(3).compactMap { request in
            request.url.flatMap { URLComponents(url: $0, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "range" }?.value }
        }
        XCTAssertEqual(ranges, ["all_time", "this_year", "this_week"])
    }

    func testChartPreviewsUseTheSamePeriodAsViewAllAndRespectHeadings() async throws {
        let album = #"{"items":[{"title":"One","in_library":true,"local_id":"record","requested":false}]}"#
        let artist = #"{"items":[{"name":"Band","musicbrainz_id":"\#(groupID)","in_library":false,"local_id":"stale"}]}"#
        let session = try await fixture(providers, challenge, token, album, artist, album).link(name: "TV") { _ in }
        let rows = DiscoverLayout(order: "popular_month,trending_month,top_month").sections.compactMap { $0.preview }
        XCTAssertEqual(rows, [.popularMonth, .trendingMonth, .topMonth])
        let result = try await session.homePicks(rows, headings: [.topMonth])
        XCTAssertEqual(result.visible, rows)
        XCTAssertEqual(calls.count, 5)
        XCTAssertEqual(result.previews[.topMonth]?.cards.count, 0)
        let owned = try XCTUnwrap(result.previews[.popularMonth]?.cards.first)
        XCTAssertEqual(owned.tile, "album:record")
        XCTAssertNil(owned.sampleItem)
        let band = try XCTUnwrap(result.previews[.trendingMonth]?.cards.first)
        XCTAssertEqual(band.tile, "artist:" + groupID)
        XCTAssertNil(try XCTUnwrap(band.guide?.items.first).local)
        let refreshed = try await result.replacing(session.homePicks([.topMonth]))
        XCTAssertEqual(refreshed.previews[.topMonth]?.cards.first?.title, "One")
        XCTAssertEqual(calls.dropFirst(3).map { $0.url?.path },
                       ["/dn/api/v3/home/popular/albums", "/dn/api/v3/home/trending/artists", "/dn/api/v3/home/your-top/albums"])
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.url?.query?.contains("range=this_month") == true })
    }

    func testPlaylistChoicesRequireOwnershipAndQueryOnlyTheChosenList() async throws {
        let api = try await fixture(providers, challenge, token, seedLists, suggestedSongs).link(name: "TV") { _ in }
        let seeds = try await api.playlistSeeds()
        XCTAssertEqual(seeds.map { $0.id }, ["mix", "weekly"])
        XCTAssertEqual(seeds.last?.category, "Generated playlists")
        XCTAssertEqual(calls.count, 4)
        let guide = try await api.suggestions(for: XCTUnwrap(seeds.first))
        XCTAssertEqual(guide.block, .playlist)
        XCTAssertEqual(guide.title, "Quiet")
        XCTAssertEqual(guide.items.first?.canPlay, true)
        XCTAssertEqual(guide.items.last?.canPlay, false)
        XCTAssertNotNil(guide.items.last?.trackPreview)
        let call = try XCTUnwrap(calls.last)
        XCTAssertEqual(call.httpMethod, "POST")
        XCTAssertEqual(call.url?.path, "/dn/api/v3/discover/playlist-suggestions")
        let json = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(call.httpBody)) as? Row)
        XCTAssertEqual(Set(json.keys), ["playlist_id", "count"])
        XCTAssertEqual(json["playlist_id"] as? String, "mix")
        XCTAssertEqual(json["count"] as? Int, 15)
    }

    func testSuggestionsRejectMismatchedListsAndMissingRoutesWithoutRetry() async throws {
        let mismatch = suggestedSongs.replacingOccurrences(of: "mix", with: "other")
        let api = try await fixture(providers, challenge, token, seedLists, mismatch, "missing").link(name: "TV") { _ in }
        let seeds = try await api.playlistSeeds()
        let seed = try XCTUnwrap(seeds.first)
        for _ in 0..<2 {
            do { _ = try await api.suggestions(for: seed); XCTFail("Expected unavailable suggestions") }
            catch DNError.invalidResponse {}
        }
        XCTAssertEqual(calls.count, 6)
        XCTAssertEqual(DiscoverLayout(order: "playlist_discovery").shortcuts, [.playlist])
        XCTAssertFalse(DiscoverLayout().shortcuts.contains(.playlist))
    }

    func testShortcutsAndPreviewsAreIndependent() {
        let layout = DiscoverLayout(order: "preview_week,weekly_set,concerts")
        XCTAssertEqual(layout.shortcuts, [.week])
        XCTAssertEqual(layout.rows([], []).map { $0.block.preview }, [.week, .concerts])
        XCTAssertFalse(DiscoverLayout().sections.contains { $0.preview != nil })
    }

    func testChartReturnAfterFailedRefreshFollowsReleaseAcrossLibraryArrival() async throws {
        let original = #"{"items":[{"title":"Same","musicbrainz_id":"\#(groupID)"},{"title":"Same","in_library":true,"local_id":"a"}]}"#
        let fresh = #"{"items":[{"title":"Same","in_library":true,"local_id":"a"},{"title":"Renamed","musicbrainz_id":"\#(groupID)","in_library":true,"local_id":"b"}]}"#
        let api = try await fixture(providers, challenge, token, original, "missing", fresh).link(name: "TV") { _ in }
        let first = try await api.homePicks([.popularMonth])
        let key = try XCTUnwrap(first.previews[.popularMonth]?.cards.first).returnKey(0)
        let stale = try await first.replacing(api.homePicks([.popularMonth]), keepUnavailable: true)
        XCTAssertEqual(stale.unavailable, [.popularMonth])
        XCTAssertEqual(stale.previews[.popularMonth]?.cards.returnIndex(key, capacity: 2), 0)
        let retry = try await stale.replacing(api.homePicks(stale.unavailable), keepUnavailable: true)
        let cards = try XCTUnwrap(retry.previews[.popularMonth]?.cards)
        XCTAssertTrue(retry.unavailable.isEmpty)
        XCTAssertEqual(cards.returnIndex(key, capacity: 2), 1)
        XCTAssertEqual(cards.returnIndex(key, capacity: 1), 0)
        XCTAssertEqual(cards.returnIndex("card:0:", capacity: 2), 0)
    }

    func testChartReturnDistinguishesRecordingsWithTheSameCover() async throws {
        let songs = suggestedSongs.replacingOccurrences(of: #""Sample""#, with: #""Song","album_name":"Album","local_album_id":"local""#)
        let api = try await fixture(providers, challenge, token, seedLists, songs).link(name: "TV") { _ in }
        let seeds = try await api.playlistSeeds()
        let guide = try await api.suggestions(for: XCTUnwrap(seeds.first))
        let cards = guide.preview(capacity: 2).cards
        XCTAssertEqual(cards.first?.tile, "album:local")
        XCTAssertEqual(cards.first?.tile, cards.last?.tile)
        let key = try XCTUnwrap(cards.first).returnKey(0)
        XCTAssertEqual(Array(cards.reversed()).returnIndex(key, capacity: 2), 1)
    }

    func testWeeklyRemotePositionFollowsIdentityAndClampsToVisibleCards() async throws {
        let api = try await fixture(providers, challenge, token, previewWeek).link(name: "TV") { _ in }
        let cards = try await api.discoveryPreview(.week).cards
        let owned = try XCTUnwrap(cards.last).returnKey(1)
        let suggested = try XCTUnwrap(cards.first).returnKey(0)
        let reordered = Array(cards.reversed())
        XCTAssertEqual(reordered.returnIndex(owned, capacity: 2), 0)
        XCTAssertEqual(reordered.returnIndex(suggested, capacity: 2), 1)
        XCTAssertEqual(reordered.returnIndex(suggested, capacity: 1), 0)
        XCTAssertEqual(Array(cards.prefix(1)).returnIndex(owned, capacity: 2), 0)
        XCTAssertNil(cards.returnIndex(owned, capacity: 0))
        XCTAssertNil(cards.returnIndex("card:-1", capacity: 2))
    }

    func testIndependentRetrySkipsHiddenAndDuplicateReads() async throws {
        let artist = #"{"artists":[{"name":"Band","artist_mbid":"\#(groupID)"}]}"#
        let api = try await fixture(providers, challenge, token, previewWeek, "missing", artist).link(name: "TV") { _ in }
        let first = try await api.homePicks([.week, .following, .week, .later], headings: [.later])
        XCTAssertEqual(calls.dropFirst(3).map { $0.url?.path }, ["/dn/api/v3/discover/week", "/dn/api/v3/following/artists"])
        XCTAssertEqual(first.unavailable, [.following])
        let next = try await first.replacing(api.homePicks(first.unavailable))
        XCTAssertTrue(next.unavailable.isEmpty)
        XCTAssertEqual(next.visible, [.week, .following, .later])
        XCTAssertEqual(next.previews[.later]?.cards.count, 0)
        XCTAssertEqual(next.previews[.week]?.cards.map { $0.tile }, ["group:" + groupID, "album:local"])
        let weekly = try XCTUnwrap(next.previews[.week])
        XCTAssertEqual(weekly.summary(.en), "1/2 answered · Hello")
        XCTAssertEqual(weekly.summary(.ja), "1/2 回答済み · Hello")
        XCTAssertEqual(weekly.cards.first?.recommendationDetail, "Near The Harbour")
        XCTAssertEqual(next.previews[.later]?.summary(.en), "")
        let card = try XCTUnwrap(next.previews[.following]?.cards.first)
        XCTAssertEqual(card.tile, "artist:" + groupID)
        XCTAssertNil(try XCTUnwrap(card.guide?.items.first).local)
    }

    func testNextPickSharesHomeReadAndRechecksIdentityBeforeActions() async throws {
        let teaser = """
            {"sections":[{"key":"library_albums","content":{"shape":"shelf","shelf":{
            "items":[{"kind":"album","local_id":"b","title":"Two"}]}}}],"discover_preview":{
            "next":{"pick_no":2,"reason":"From a favorite","album":{"title":"New","artist_name":"Band","musicbrainz_id":"\(groupID)"}}}}
            """
        let done = #"{"sections":[],"discover_preview":{"next":null,"next_set_at":1700000000000}}"#
        let api = try await fixture(providers, challenge, token, teaser, previewWeek, done, #"{"sections":[]}"#).link(name: "TV") { _ in }
        let pick = HomeShelf.nextPick
        XCTAssertEqual(DiscoverLayout(order: pick.rawValue).sections.first?.preview, pick)
        let heading = try await api.homePicks([pick], headings: [pick])
        XCTAssertEqual(heading.previews[pick]?.cards.count, 0)
        XCTAssertEqual(calls.count, 3)
        let home = try await api.homeBoard([pick, .libraryAlbums])
        XCTAssertEqual(calls.dropFirst(3).map { $0.url?.path }, ["/dn/api/v3/home"])
        XCTAssertEqual(home.picks.first?.pin.key, "b")
        let result = try XCTUnwrap(home.previews[pick])
        XCTAssertEqual(result.note, "From a favorite")
        XCTAssertEqual(result.summary(.en), result.note)
        let card = try XCTUnwrap(result.cards.first)
        XCTAssertEqual(card.tile, "group:" + groupID)
        XCTAssertEqual(card.sampleItem?.title, "New")
        XCTAssertEqual(card.sampleItem?.artist, "Band")
        let selected = try await api.weekly(XCTUnwrap(pick.weekly)).selected(XCTUnwrap(card.weekly))
        XCTAssertEqual(selected.albums.first?.title, "New")
        let finished = try await api.homePicks([pick])
        XCTAssertEqual(finished.previews[pick]?.cards.count, 0)
        XCTAssertEqual(finished.previews[pick]?.note, "Next set " + weeklyDate(1700000000.0))
        let absent = try await api.homePicks([pick])
        XCTAssertEqual(absent.previews[pick]?.cards.count, 0)
    }

    func testWeeklyPagingReplacesPicksInPlaceOnlyWithinTheSameWeek() async throws {
        let api = try await fixture(providers, challenge, token, """
        {"items":[{"week_start_at":1700000000000,"picks":[
        {"album":{"title":"Original","musicbrainz_id":"\(groupID)","local_id":"a","place":"yours"}},
        {"album":{"title":"Local","local_id":"b","in_library":true}},
        {"album":{"title":"Same","artist_name":"A"}},
        {"album":{"title":"Same","artist_name":"B"}}]},
        {"week_start_at":1699395200000,"picks":[{"album":{"title":"Repeat","musicbrainz_id":"\(groupID)"}}]}],
        "next_cursor":"p2"}
        """, """
        {"items":[{"week_start_at":1700000000,"picks":[
        {"album":{"title":"Extra"}},
        {"state":"arrived","plays":3,"album":{"title":"Changed","musicbrainz_id":"\(groupID)","local_id":"c","place":"waiting"}},
        {"album":{"title":"Renamed","local_id":"b","in_library":true}},
        {"plays":4,"album":{"title":"Same","artist_name":"A"}}]}],
        "record":{"picked":6,"sampled":1,"answers":{"kept":2}},"next_cursor":"p3"}
        """).link(name: "TV") { _ in }
        let first = try await api.weekly(.past)
        XCTAssertTrue(first.albums.first?.playable == true)
        let more = try await api.weekly(.past, cursor: first.next)
        let page = first.appending(more)
        XCTAssertEqual(page.albums.map(\.title), ["Changed", "Renamed", "Same", "Same", "Extra", "Repeat"])
        XCTAssertEqual(page.albums.first?.local?.key, "c")
        XCTAssertEqual(page.albums.first?.playable, false)
        XCTAssertEqual(page.albums.first?.plays, 3)
        XCTAssertEqual(page.albums.dropFirst(2).first?.plays, 4)
        XCTAssertEqual(page.albums.dropFirst(3).first?.artist, "B")
        XCTAssertEqual(page.next, "p3")
        XCTAssertEqual(page.note, "All weeks · 6 picks · 1 sampled · 2 kept")
        XCTAssertFalse(page.updating)
    }

    func testWeeklyUpdatingOnlyForPendingWeekAndSurvivesSaving() async throws {
        let api = try await fixture(providers, challenge, token,
            #"{"status":"being_set_out"}"#, #"{"status":"reading_history","set":null}"#,
            previewWeek.replacingOccurrences(of: "ready", with: "kept_last_week"), previewWeek,
            #"{"status":"nothing_yet"}"#, #"{"status":"reading_history","items":[]}"#).link(name: "TV") { _ in }
        let preparing = try await api.weekly(.week)
        let reading = try await api.weekly(.week)
        let page = try await api.weekly(.week)
        let ready = try await api.weekly(.week)
        let empty = try await api.weekly(.week)
        let more = try await api.weekly(.further)
        XCTAssertTrue(preparing.updating)
        XCTAssertTrue(reading.updating)
        XCTAssertTrue(page.updating)
        XCTAssertTrue(page.afterLater(.week, group: groupID, saved: true).updating)
        XCTAssertFalse(ready.updating)
        XCTAssertFalse(empty.updating)
        XCTAssertFalse(more.updating)
    }

    func testWeeklyRejectsMalformedRefreshButAcceptsEmptyAndPartiallyValidSets() async throws {
        let api = try await fixture(providers, challenge, token,
            #"{"status":"ready"}"#, #"{"status":"ready","set":{}}"#,
            #"{"status":"ready","set":{"picks":{}}}"#, #"{"status":"ready","set":{"picks":[null,{},{"album":{}}]}}"#,
            #"{"status":"ready","set":{"picks":[]}}"#,
            #"{"status":"ready","set":{"picks":[null,{"album":{"title":"One"}}]}}"#).link(name: "TV") { _ in }
        for _ in 0..<4 {
            do { _ = try await api.weekly(.week); XCTFail("Accepted a malformed weekly set") }
            catch DNError.invalidResponse {}
        }
        let empty = try await api.weekly(.week)
        let partial = try await api.weekly(.week)
        XCTAssertTrue(empty.albums.isEmpty)
        XCTAssertEqual(partial.albums.map(\.title), ["One"])
    }

    func testWeeklyDatesUseMillisecondsForCurrentAndPastSets() async throws {
        let api = try await fixture(providers, challenge, token,
            #"{"status":"ready","set":{"next_set_at":1700000000000,"picks":[]}}"#,
            #"{"items":[{"week_start_at":1700000000000,"picks":[{"album":{"title":"Test"}}]}]}"#).link(name: "TV") { _ in }
        let day = weeklyDate(1700000000.0)
        XCTAssertFalse(day.isEmpty)
        let week = try await api.weekly(.week)
        let past = try await api.weekly(.past)
        XCTAssertEqual(week.note, "Next set " + day)
        XCTAssertEqual(past.albums.first?.heading, day)
        XCTAssertTrue(weeklyDate(Double.infinity).isEmpty)
    }

    func testFailedOrRemovedPickNeverRestoresOldShelfActions() async throws {
        let api = try await fixture(providers, challenge, token, previewWeek, "lost-network",
            previewWeek.replacingOccurrences(of: "open", with: "later")).link(name: "Phone") { _ in }
        let page = try await api.weekly(.week)
        let pick = try XCTUnwrap(page.albums.first)
        XCTAssertTrue(pick.actions(.week).contains(.request))
        let failed = try? await api.weekly(.week)
        XCTAssertNil(pick.confirmed(in: failed))
        let refreshed = try await api.weekly(.week).selected(pick)
        let saved = try XCTUnwrap(pick.confirmed(in: refreshed))
        XCTAssertTrue(saved.saved)
        XCTAssertFalse(saved.canSave)
        XCTAssertNil(pick.confirmed(in: refreshed.afterLater(.later, group: groupID, saved: false)))
    }

    func testChangedWeekNeverUsesOldPositionOrTitle() async throws {
        let changed = previewWeek.replacingOccurrences(of: groupID, with: "22222222-2222-4222-8222-222222222222")
        let api = try await fixture(providers, challenge, token, previewWeek,
            previewWeek.replacingOccurrences(of: "open", with: "later"), changed).link(name: "TV") { _ in }
        let page = try await api.homePicks([.week])
        let pick = try XCTUnwrap(page.previews[.week]?.cards.first?.weekly)
        XCTAssertTrue(pick.canSave)
        let fresh = try await api.weekly(.week).selected(pick)
        XCTAssertEqual(fresh.albums.first?.saved, true)
        let stale = try await api.weekly(.week).selected(pick)
        XCTAssertTrue(stale.albums.isEmpty)
    }

    func testFollowedReleasesAndUnconfiguredConcerts() async throws {
        let releases = #"{"items":[{"title":"New","artist_name":"Band","release_group_mbid":"\#(groupID)","in_library":false}]}"#
        let api = try await fixture(providers, challenge, token, releases, #"{"configured":false,"items":[]}"#).link(name: "TV") { _ in }
        let page = try await api.homePicks([.followedReleases, .concerts])
        let card = try XCTUnwrap(page.previews[.followedReleases]?.cards.first)
        XCTAssertEqual(card.tile, "group:" + groupID)
        XCTAssertFalse(try XCTUnwrap(card.guide?.items.first).canPlay)
        XCTAssertEqual(page.previews[.concerts]?.note.contains("configured"), true)
    }
}
