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
        let session = try await fixture(providers, challenge, token, matches, favorites, finalPage, #"{"items":[]}"#)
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
