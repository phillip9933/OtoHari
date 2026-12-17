import XCTest
@testable import OtoHariCore
@testable import OtoHariHome

private actor BoardRequests {
    var active = 0, peak = 0, historyReads = 0

    func load(_ path: String) async throws -> Reply {
        active += 1
        peak = max(peak, active)
        defer { active -= 1 }
        // Let the first batch overlap even on a slow CI worker.
        for _ in 0..<200 where peak < 3 { try await Task.sleep(nanoseconds: 5_000_000) }
        if path.hasSuffix("/home") { try await Task.sleep(nanoseconds: 10_000_000) }
        if path.hasSuffix("/home") {
            historyReads += 1
            return Reply(status: 200, data: Data(boardHistory.utf8))
        }
        if path.hasSuffix("/tracks") { return Reply(status: 200, data: Data(boardFirst.utf8)) }
        return Reply(status: 404, data: Data())
    }
}

final class LibraryBoardClientTests: ClientFixture {
    func testSavedPlaylistReadsOnlyCurrentMembershipAndKeepsRepeats() throws {
        let regular = Pin(.playlist, "shared", "Road trip")
        let smart = Pin(.smart, "shared", "Road trip")
        let layout = HomeLayout(pins: [regular, smart])
        let a = try XCTUnwrap(DownloadCollection(regular))
        let b = try XCTUnwrap(DownloadCollection(smart))
        var downloads = DownloadIndex()
        downloads.policy.sources = [a, b]
        downloads.excluded = ["skip"]
        downloads.members = [a.id: ["b", "skip", "a", "b"], b.id: ["c", "c"]]
        XCTAssertEqual(layout.savedBatch(Pin(.playlist, "shared", "Renamed"), downloads: downloads), ["b", "a", "b"])
        XCTAssertEqual(layout.savedBatch(smart, downloads: downloads), ["c", "c"])
        downloads.policy.sources = [b]
        XCTAssertTrue(layout.savedBatch(regular, downloads: downloads).isEmpty)
        XCTAssertTrue(layout.savedBatch(smart, downloads: DownloadIndex()).isEmpty)
        XCTAssertTrue(layout.savedBatch(Pin(.album, "shared", "Road trip"), downloads: downloads).isEmpty)
    }

    func testMixedHomeChartsKeepRankAndOfferCatalogActions() async throws {
        let api = try await fixture(providers, challenge, token, #"{"sections":[{"key":"trending_artists","content":{"shape":"shelf","shelf":{"type":"artists","source":"listenbrainz","items":[{"kind":"artist","name":"Band","musicbrainz_id":"514914c2-19cb-4909-930b-c271b6d672af"}]}}},{"key":"popular_albums","content":{"shape":"shelf","shelf":{"type":"albums","source":"listenbrainz","items":[{"kind":"album","title":"New","artist_name":"Band","musicbrainz_id":"5e23baec-7626-4d0f-a73a-5a41d51ceb74","in_library":false},{"kind":"album","title":"Owned","artist_name":"Band","in_library":true,"local_id":"mine"}]}}},{"key":"your_top_albums","content":{"shape":"shelf","shelf":{"type":"albums","source":"listenbrainz","items":[{"kind":"album","title":"Owned","artist_name":"Band","in_library":true,"local_id":"mine"}]}}},{"key":"favorite_artists","content":{"shape":"shelf","shelf":{"type":"tracks","source":"listenbrainz","items":[{"kind":"track","title":"Favorite","artist_name":"Band"}]}}}]}"#, #"{"items":[{"id":"fav1","album_id":"signal","album_title":"Station","artist_name":"Band","title":"Favorite"}]}"#, #"{"limit":10,"items":[{"artist_mbid":"514914c2-19cb-4909-930b-c271b6d672af","artist_name":"Band","stated_at":100}]}"#, #"{"sections":[{"key":"new_from_your_artists","content":{"shape":"new_releases","new_releases":{"releases":[{"album":{"kind":"album","title":"New","artist_name":"Band","musicbrainz_id":"5e23baec-7626-4d0f-a73a-5a41d51ceb74","in_library":false}}]}}}]}"#)
            .link(name: "TV") { _ in }
        let rows: [HomeShelf] = [.trending, .popular, .top, .artists, .loved, .newReleases]
        let board = try await api.homePicks(rows + [.highlights])
        XCTAssertEqual(board.visible, rows)
        XCTAssertEqual(calls.count, 7)
        XCTAssertEqual(board.guides(.artists).first?.items.first?.tile, "album:signal")
        XCTAssertTrue(calls.dropFirst(5).first?.url?.path.hasSuffix("/discover/stated-artists") == true)
        XCTAssertEqual(board.picks.map { $0.pin.key }, ["mine"])
        let chart = try XCTUnwrap(board.guides(.popular).first)
        XCTAssertEqual(chart.items.map { $0.title }, ["New", "Owned"])
        XCTAssertEqual(chart.items.first?.album?.owned, false)
        XCTAssertEqual(chart.items.last?.album?.albumID, "mine")
        XCTAssertEqual(chart.preview(capacity: 1).cards.first?.guide?.items.first?.title, "New")
        for shelf in [HomeShelf.loved, .trending] {
            XCTAssertEqual(board.guides(shelf).first?.items.first?.artist?.id, "514914c2-19cb-4909-930b-c271b6d672af")
        }
        XCTAssertEqual(board.guides(.artists).first?.items.first?.trackPreview?.title, "Favorite")
        XCTAssertTrue(board.guides(.newReleases).first?.releases == true)
        XCTAssertTrue(board.highlights.isEmpty)
    }

    func testPlayedAlbumsShareHistoryAndResolveOnlyWhenSelected() async throws {
        let doc = #"{"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{"type":"tracks","source":"local","items":[{"kind":"track","artist_name":"Band","title":"One","album_name":"First","cover_url":"/api/v3/covers/release-group/514914c2-19cb-4909-930b-c271b6d672af?size=250"},{"kind":"track","artist_name":"Band","title":"Two","album_name":"First","release_group_mbid":"514914c2-19cb-4909-930b-c271b6d672af"},{"kind":"track","artist_name":"Band","title":"Three","album_name":"Untrusted","cover_url":"https://example.test/api/v3/covers/release-group/514914c2-19cb-4909-930b-c271b6d672af?size=250"},{"kind":"track","artist_name":"Band","title":"Song &","album_name":"Album","musicbrainz_id":"5e23baec-7626-4d0f-a73a-5a41d51ceb74"},{"kind":"track","artist_name":"Band","title":"Song","album_name":"Direct","local_album_id":"direct"},{"kind":"track","artist_name":"Band","title":"Last","album_name":"Wrong","musicbrainz_id":"514914c2-19cb-4909-930b-c271b6d672af"}]}}}]}"#
        let hit = #"{"items": [{"album_id": "resolved", "release_group_mbid": "514914c2-19cb-4909-930b-c271b6d672af"}]}"#
        let api = try await fixture(providers, challenge, token, doc, hit, boardSame,
                                    boardSame.replacingOccurrences(of: "5e23baec-7626-4d0f-a73a-5a41d51ceb74", with: "514914c2-19cb-4909-930b-c271b6d672af"),
                                    hit.replacingOccurrences(of: "514914c2-19cb-4909-930b-c271b6d672af", with: "5e23baec-7626-4d0f-a73a-5a41d51ceb74"), boardExternal)
            .link(name: "TV") { _ in }
        let board = try await api.homeBoard([.listens, .played])
        XCTAssertEqual(board.visible, [.listens, .played])
        XCTAssertEqual(board.history?.listens.count, 6)
        let albums = try XCTUnwrap(board.albumHistory?.listens)
        XCTAssertEqual(albums.map { $0.title }, ["First", "Album", "Direct", "Wrong"])
        guard albums.count == 4 else { return }
        XCTAssertEqual(albums[0].tile, "group:514914c2-19cb-4909-930b-c271b6d672af")
        let skipped = try await api.findListen(albums[0])
        XCTAssertNil(skipped.track)
        let direct = try await api.listenAlbum(albums[2])
        XCTAssertEqual(direct?.key, "direct")
        XCTAssertEqual(calls.count, 4)
        let resolved = try await api.listenAlbum(albums[0])
        XCTAssertEqual(resolved?.key, "resolved")
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/albums/match/514914c2-19cb-4909-930b-c271b6d672af") == true)
        let viaTrack = try await api.listenAlbum(albums[1])
        XCTAssertEqual(viaTrack?.key, "album")
        let wrong = try await api.listenAlbum(albums[3])
        XCTAssertNil(wrong)
        do {
            _ = try await api.listenAlbum(albums[0])
            XCTFail("Unexpected release group accepted")
        } catch {}
        let refreshed = try await board.replacing(api.homeBoard([.played]))
        XCTAssertNil(refreshed.albumHistory)
        XCTAssertEqual(refreshed.history?.listens, board.history?.listens)
    }

    func testDownloadedSearchCarriesLibraryYearsThroughPinsAndQueue() async throws {
        let a = boardA.replacingOccurrences(of: #""date_added":120"#, with: #""date_added":120,"year":1998,"format":"FLAC""#)
        let c = boardC.replacingOccurrences(of: #""date_added":null"#, with: #""year":1998.5,"format":"not/a/codec""#)
        let page = #"{"items":[\#(a),\#(boardB),\#(c)]}"#
        let api = try await fixture(providers, challenge, token, page).link(name: "Phone") { _ in }
        let songs = try await api.tracks(favorites: false).items
        XCTAssertEqual(songs.map(\.year), [1998, nil, nil])
        XCTAssertEqual(songs.map(\.format), ["flac", nil, nil])
        let pins = try JSONDecoder().decode([Pin].self, from: JSONEncoder().encode(songs.map(\.pin)))
        XCTAssertEqual(pins.compactMap(\.directTrack), songs)
        let search = try await DownloadSearch(DownloadedLibrary(songs, index: nil, feedback: FeedbackLedger()))
        let found = try await search.results("Bánd １９９８")
        XCTAssertEqual(Set(found.keys), [.albums, .tracks])
        XCTAssertEqual(found[.tracks]?.songs, [songs[0]])
        XCTAssertEqual(found[.albums]?.picks.first?.tracks.map(\.id), ["b", "a"])
        XCTAssertEqual(songs.filter(DownloadSearch.matchesSong("1998 guest")), [songs[0]])
        let guest = try await DownloadSearch.savedSongs(songs, query: "1998 guest")
        let band = try await DownloadSearch.savedSongs(Array(songs.reversed()), query: "Band")
        XCTAssertEqual(guest, [songs[0]])
        XCTAssertEqual(band, Array(songs.reversed()))
        XCTAssertEqual(DownloadSearch.subtitle(try XCTUnwrap(found[.tracks]?.picks.first)), "Guest · 1998 · FLAC")
        XCTAssertEqual(DownloadSearch.subtitle(try XCTUnwrap(found[.albums]?.picks.first)), "Band · 1998 · 2 saved")
    }

    func testDownloadedYearAndFormatRulesOnlyUseMembershipForUnknownResults() async throws {
        let api = try await fixture(providers, challenge, token, boardTracks).link(name: "Phone") { _ in }
        var songs = try await api.tracks(favorites: false).items
        songs[0].year = 1999
        songs[0].format = "flac"
        songs[1].year = 2000
        songs[1].format = "mp3"
        let marks = try FeedbackLedger().editing("c", .rating, 5)
        let disk = DownloadedLibrary(songs, index: nil, feedback: marks)
        let range = SmartRules(extras: [.from: "1990", .through: "1999", .formats: "FLAC,alac"])
        var row = FilteredSection()
        row.name = "Saved"
        row.rules = range
        func ids(_ rules: SmartRules) -> [String]? {
            var copy = row
            copy.rules = rules
            return disk.filtered(copy)?.songs().map(\.id)
        }
        XCTAssertEqual(ids(range), ["a"])
        var lossy = TrackFilter()
        lossy.encoding = .lossy
        XCTAssertEqual(ids(SmartRules(filter: lossy)), ["b"])
        XCTAssertEqual(ids(SmartRules(extras: [.without: "mp3"])), ["a"])
        var nested = SmartRules(any: true, groups: [range])
        nested.filter.rating = 5
        XCTAssertEqual(ids(nested), ["a","c"])
        nested.any = false
        XCTAssertEqual(ids(nested), [])
        XCTAssertEqual(ids(SmartRules(extras: [.year: "2000"])), ["b"])
        let collection = try XCTUnwrap(DownloadCollection(row))
        var index = DownloadIndex()
        index.policy.sources = [collection]
        index.members[collection.id] = ["b","c"]
        func restored() -> [String]? {
            DownloadedLibrary(songs, index: index, feedback: marks).filtered(row)?.songs().map(\.id)
        }
        XCTAssertEqual(restored(), ["a","c"])
        index.excluded = ["c"]
        XCTAssertEqual(restored(), ["a"])
    }

    func testDeviceSearchKeepsOnlyFilesWithoutLosingRepeatsOrIdentity() async throws {
        let api = try await fixture(providers, challenge, token, boardTracks).link(name: "Phone") { _ in }
        let songs = try await api.tracks(favorites: false).items
        let source = try XCTUnwrap(DownloadCollection(Pin(.playlist, "one", "Café Mix")))
        var index = DownloadIndex()
        index.policy.sources = [source]
        index.members = [source.id: ["b", "missing", "a", "b"]]
        let search = try await DownloadSearch(DownloadedLibrary(songs + songs.prefix(1), index: index, feedback: FeedbackLedger()))
        let all = try await search.results(" ")
        XCTAssertEqual(Set(all.keys), Set(DownloadSearch.categories))
        let playlist = try await search.results("ＭＩＸ  cafe")
        XCTAssertEqual(playlist[.playlists]?.picks.first?.tracks.map(\.id), ["b", "a", "b"])
        let term = "  GUEST   rock album Bánd Song rock"
        let tracks = try await search.results(term)
        XCTAssertEqual(tracks[.tracks]?.songs, Array(songs.prefix(2)))
        XCTAssertEqual(songs.filter(DownloadSearch.matchesSong(term)), Array(songs.prefix(2)))
        let albums = try await search.results("Band album", scope: .albums)
        XCTAssertEqual(Array(albums.keys), [.albums])
        XCTAssertEqual(albums[.albums]?.picks.count, 2)
        let artists = try await search.results("band")
        XCTAssertEqual(artists[.artists]?.picks.count, 2)
        let genres = try await search.results("rock")
        XCTAssertEqual(genres[.genres]?.picks.first?.tracks.count, 2)
        let guest = try await search.results("guest", scope: .artists)
        XCTAssertTrue(guest.isEmpty)
        let empty = try await DownloadSearch(DownloadedLibrary([], index: index, feedback: FeedbackLedger())).results("")
        XCTAssertTrue(empty.isEmpty)
    }

    func testDownloadedStationAndDailyMixKeepOnlyLastMatchingFilesInOrder() async throws {
        let api = try await fixture(providers, challenge, token, boardTracks).link(name: "TV") { _ in }
        let songs = try await api.tracks(favorites: false).items
        let station = Pin(.radio, "genre:ROCK", "Rock")
        let mix = Pin(.mix, "slot", "Morning")
        let old = HomeLayout(pins: [station, mix, Pin(.radio, "artist:guest", "Guest")], recent: false)
        let batch = [songs[2], songs[1], songs[2], songs[0]]
        var updated = old
        updated.rememberBatch(station, songs: batch)
        updated.rememberBatch(mix, songs: batch)
        updated.rememberBatch(mix, songs: [])
        updated.refreshDailyMixes([Pick(mix, "Daily mixes")])
        let data = try JSONEncoder().encode(updated.pins)
        var layout = HomeLayout(pins: try JSONDecoder().decode([Pin].self, from: data), recent: false)
        let disk = DownloadedLibrary([songs[0], songs[2]], index: nil, feedback: FeedbackLedger())
        let picks = try XCTUnwrap(disk.home(layout).first?.page?.picks)
        XCTAssertEqual(picks.map(\.pin.id), [station.id, mix.id])
        XCTAssertEqual(picks.map { $0.tracks.map(\.id).joined() }, ["cca", "cca"])
        XCTAssertEqual(layout.savedBatch(mix), batch.map(\.id))
        XCTAssertEqual(layout.savedBatch(station), batch.map(\.id))
        XCTAssertTrue(layout.savedBatch(Pin(.mix, "slot", "Evening")).isEmpty)
        let savedStation = layout.pins[0]
        layout.refreshDailyMixes([], opened: Pin(.mix, "slot", "Evening"))
        XCTAssertTrue(layout.savedBatch(mix).isEmpty)
        layout.rememberBatch(mix, songs: batch)
        XCTAssertEqual(disk.home(layout).first?.page?.picks.map(\.pin.id), [station.id])
        layout.toggle(station)
        XCTAssertTrue(layout.savedBatch(savedStation).isEmpty)
        XCTAssertTrue(disk.home(layout).isEmpty)
        let local = DownloadedLibrary([songs[1]], index: nil, feedback: FeedbackLedger())
        XCTAssertEqual(local.home(old).first?.page?.picks.map { $0.tracks }, [[songs[1]]])
        XCTAssertTrue(DownloadedLibrary([], index: nil, feedback: FeedbackLedger()).home(updated).isEmpty)
    }

    func testDownloadedRowsRecheckFilesAndKeepTheTappedOccurrence() async throws {
        let api = try await fixture(providers, challenge, token, boardTracks).link(name: "TV") { _ in }
        let saved = try await api.tracks(favorites: false).items
        let rows = [saved[0], saved[1], saved[2], saved[0], saved[1]]
        let local = Dictionary(uniqueKeysWithValues: saved.dropFirst().map { ($0.id, $0) })
        func select(_ i: Int?) -> QuickSelection? {
            QuickSelection.fromDownloads(rows, at: i) { local[$0] }
        }
        XCTAssertNil(select(-1))
        XCTAssertNil(select(5))
        XCTAssertNil(select(3))
        XCTAssertNil(QuickSelection.fromDownloads(rows, at: nil) { _ in nil })
        XCTAssertEqual(select(nil)?.index, 0)
        let chosen = try XCTUnwrap(select(4))
        XCTAssertTrue(chosen.downloaded)
        XCTAssertNil(chosen.next)
        XCTAssertEqual(chosen.tracks, [saved[1], saved[2], saved[1]])
        XCTAssertEqual(chosen.index, 2)
        XCTAssertEqual(rows.playingRow(in: chosen.tracks, at: chosen.index), 4)
    }

    func testDownloadedHomeKeepsPinIdentityAndExactPlaylistOrder() async throws {
        let api = try await fixture(providers, challenge, token, boardTracks).link(name: "TV") { _ in }
        let saved = try await api.tracks(favorites: false).items
        let playlist = Pin(.playlist, "one", "Playlist")
        let smart = Pin(.smart, "one", "Smart")
        var rules = SmartRules()
        rules.filter.rating = 4
        let list = DeviceList(title: "My mix", rules: rules)
        var index = DownloadIndex()
        let sources = try [playlist, smart].map { try XCTUnwrap(DownloadCollection($0)) }
        index.policy.sources = sources
        index.members = [sources[0].id: ["b","missing","a","b"], sources[1].id: ["c"]]
        let pins = [Pin(.album, "album", "Album"), Pin(.artist, "two", "Band"),
                    Pin(.artist, "guest", "Guest"), Pin(.track, "a", "Song"),
                    playlist, smart, list.pin, Pin(.genre, "Rock", "Rock"), Pin(.track, "missing", "Song"),
                    Pin(.album, "missing", "Album"), Pin(.mix, "mix", "Today")]
        let layout = HomeLayout(pins: pins, recent: false, shelves: [.playlists, .smart], smart: [list])
        let disk = DownloadedLibrary(saved + saved.prefix(1), index: index, feedback: FeedbackLedger())
        let rows = disk.home(layout, matches: [list.id: ["b", "missing"]])
        XCTAssertEqual(rows.map(\.id), ["pins", "playlists", "smart_playlists"])
        let picks = try XCTUnwrap(rows.first?.page?.picks)
        XCTAssertEqual(picks.map(\.pin), Array(pins.prefix(8)))
        XCTAssertEqual((-1...8).filter { rows[0].playbackPin(at: $0) != nil }, [0, 1, 2, 4, 7])
        XCTAssertEqual(rows[0].playbackPin(at: 4)?.tracks.map(\.id), ["b", "a", "b"])
        XCTAssertNil(rows[1].playbackPin(at: 0))
        XCTAssertEqual(picks.map { $0.tracks.map(\.id).joined() }, ["ba", "c", "bac", "a", "bab", "c", "b", "ba"])
        XCTAssertEqual(rows[1].preview().map(\.pin), [playlist])
        XCTAssertEqual(rows[2].preview().map(\.pin), [list.pin, smart])
        XCTAssertTrue(DownloadedLibrary([], index: index, feedback: FeedbackLedger()).home(layout).isEmpty)
        XCTAssertEqual(layout.pins, pins)
        XCTAssertEqual(calls.count, 4)
    }

    func testOfflineMixUsesOnlyMatchingSeedsWhenNoPlannedFilesRemain() throws {
        let artist = "514914C2-19CB-4909-930B-C271B6D672AF"
        let album = "414914c2-19cb-4909-930b-c271b6d672af"
        let other = "314914c2-19cb-4909-930b-c271b6d672af"
        func track(_ i: Int, _ band: String, _ record: String) -> Track {
            var song = Track(id: String(i), title: "Song", artistName: "Band", albumId: album, albumTitle: "Record")
            song.artistId = artist
            song.seed = RadioSeed(["artist_mbid": band, "release_group_mbid": record])
            return song
        }
        let songs = (1...40).map { track($0, artist, other) } + [track(41, other, album), track(42, "", "")]
        let disk = DownloadedLibrary(songs + [songs[0]], index: nil, feedback: FeedbackLedger())
        var artists = LibraryMix(title: "Band", mode: .artists, seeds: [MixSeed(id: artist, title: "Band", artist: "Band", artistId: artist)])
        artists.lastPlan = ["gone"]
        let albums = LibraryMix(title: "Record", mode: .albums, seeds: [MixSeed(id: album, title: "Record", artist: "Band", artistId: artist)])
        let layout = HomeLayout(pins: [artists.pin, albums.pin], recent: false, shelves: [.savedMixes], mixes: [artists, albums])
        func project(_ seed: UInt64) -> [[[String]]] {
            disk.home(layout, shuffleSeed: seed).compactMap { row in row.page?.picks.map { $0.tracks.map(\.id) } }
        }
        let batch = project(7)
        XCTAssertEqual(batch.first, batch.last)
        let matches = try XCTUnwrap(batch.first?.first)
        XCTAssertEqual(Set(matches).count, 25)
        XCTAssertTrue(matches.allSatisfy { (1...40).contains(Int($0) ?? 0) })
        XCTAssertEqual(batch.first?.last, ["41"])
        XCTAssertEqual(batch, project(7))
        XCTAssertNotEqual(batch, project(9))
        var partial = layout
        partial.rememberMix(artists, songs: [songs[12], songs[4], track(99, artist, other)])
        XCTAssertEqual(disk.home(partial).first?.page?.picks.first?.tracks.map(\.id), ["13", "5"])
        XCTAssertTrue(DownloadedLibrary([songs[41]], index: nil, feedback: FeedbackLedger()).home(layout).isEmpty)
        XCTAssertEqual(layout.mixes.first?.lastPlan, ["gone"])
    }

    func testOfflineMixAndPlaylistCollagesUseOnlyAvailableAlbums() async throws {
        let api = try await fixture(providers, challenge, token, boardTracks).link(name: "TV") { _ in }
        let saved = try await api.tracks(favorites: false).items
        let seed = MixSeed(id: UUID().uuidString, title: "Album", artist: "Band", artistId: "")
        var mix = LibraryMix(title: "My records", mode: .albums, seeds: [seed])
        mix.lastPlan = ["c", "not-saved", "b", "a"]
        let list = try XCTUnwrap(DownloadCollection(Pin(.playlist, "playlist", "My list")))
        var index = DownloadIndex()
        index.policy.sources = [list]
        index.excluded = ["b"]
        index.members[list.id] = ["a", "b", "a", "c"]
        let layout = HomeLayout(pins: [mix.pin], recent: false, shelves: [.playlists, .savedMixes], mixes: [mix])
        let rows = DownloadedLibrary(saved, index: index, feedback: FeedbackLedger()).home(layout)
        XCTAssertEqual(rows.count, 3)
        guard rows.count == 3 else { return }
        XCTAssertEqual(rows.first?.preview().first?.art.parts, ["album:old", "album:album"])
        XCTAssertEqual(rows[1].preview().first?.art.parts, ["album:album", "album:old"])
        XCTAssertEqual(rows[1].preview().first?.tracks.map(\.id), ["a", "a", "c"])
        XCTAssertEqual(rows.first?.preview().first?.art, rows.last?.preview().first?.art)
    }

    func testDownloadedHomePositionsRatingsAndLimitedPreviews() async throws {
        let api = try await fixture(providers, challenge, token, boardTracks).link(name: "TV") { _ in }
        let saved = try await api.tracks(favorites: false).items
        let marks = try FeedbackLedger().editing("a", .favorite, 1).editing("b", .rating, 4).editing("c", .rating, 3)
        let library = DownloadedLibrary(saved, index: nil, feedback: marks)
        let layout = HomeLayout(shelves: [.week, .rated, .favorites, .libraryAlbums, .libraryArtists, .genres, .added, .shuffle])
        var section = FilteredSection()
        section.name = "Guest songs"
        section.query = "guest"
        var style = ShelfDisplay(suggested: "library.tracks")
        style.preview = false
        var slot = SectionSlot()
        slot.after = 1
        slot.display = style
        section.home = slot
        var hidden = FilteredSection()
        hidden.name = "In Library only"
        style.preview = true
        style.setRows(1)
        func project() -> [DownloadedHomeRow] {
            library.home(layout, displays: [HomeShelf.libraryAlbums.rawValue: style], filters: [section, hidden], shuffleSeed: 23)
        }
        let combined = library.home(HomeLayout(shelves: layout.shelves + [.libraryGenres]))
        XCTAssertTrue(combined.contains { $0.id == HomeShelf.libraryGenres.rawValue })
        XCTAssertFalse(combined.contains { $0.id == HomeShelf.genres.rawValue })
        let rows = project()
        let ids = [section.key] + layout.shelves.dropFirst().map(\.rawValue) + [ShelfDisplay.recent]
        XCTAssertEqual(rows.map(\.id), ids)
        guard rows.count == 9 else { return }
        XCTAssertTrue(rows[0].preview().isEmpty)
        XCTAssertEqual(rows[0].files?.count, 3)
        XCTAssertEqual(rows[1].preview().first?.pin.key, "b")
        XCTAssertEqual(rows[2].preview().first?.pin.key, "a")
        XCTAssertEqual(rows[3].preview().count, 1)
        XCTAssertEqual(rows[3].page?.count, 2)
        XCTAssertEqual(rows[4].page?.count, 2)
        XCTAssertEqual(rows[6].page?.count, 1)
        XCTAssertEqual(project()[7].files?.songs(), rows[7].files?.songs())
        XCTAssertEqual(rows[7].files?.songs().map(\.id).sorted(), ["a","b","c"])
        XCTAssertEqual(rows.last?.files?.songs().map(\.id), ["a","b"])
    }

    private func boardSession(_ requests: BoardRequests?) async throws -> DroppedNeedle.LibrarySession {
        let auth = ["providers": providers, "device": challenge, "token": token]
        let client = try DroppedNeedle(address: server, clientID: "tv", fetch: { request, _ in
            guard let url = request.url else { throw DNError.invalidResponse }
            if let body = auth[url.lastPathComponent] { return Reply(status: 200, data: Data(body.utf8)) }
            guard let requests else { throw DNError.signedOut }
            return try await requests.load(url.path)
        }, now: { 0 }, wait: { _ in })
        return try await client.link(name: "TV") { _ in }
    }

    func testIndependentSourcesAreBoundedAndMergedByShelf() async throws {
        let requests = BoardRequests()
        let api = try await boardSession(requests)
        let page = try await api.homeBoard([.listens, .tracks, .popularMonth, .shuffle, .played, .tracks, .topMonth, .rated])
        let peak = await requests.peak, historyReads = await requests.historyReads
        XCTAssertEqual(peak, 3)
        XCTAssertEqual(historyReads, 1)
        XCTAssertEqual(page.visible, [.listens, .tracks, .shuffle, .rated])
        XCTAssertEqual(page.unavailable, [.popularMonth, .topMonth])
        XCTAssertEqual(page.continuation(.tracks)?.cursor, "next+1")
        XCTAssertEqual(page.history?.listens.count, 2)
    }

    func testExpiredBoardFailsAsAWhole() async throws {
        let api = try await boardSession(nil)
        do { _ = try await api.homeBoard([.listens, .tracks]); XCTFail("Expected sign-out") }
        catch DNError.signedOut {}
    }

    func testHomeBuildsFinishIndependentlyAcrossTrackPaging() async throws {
        let cold = #"{"refreshing":true,"sections":[]}"#
        let session = try await fixture(providers, challenge, token, cold, boardFirst, cold, boardTracks,
                                        #"{"refreshing":false,"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[{"id":"daily-1","name":"Morning","tracks":[{"local_track_id":"1","title":"First","artist_name":"Band","file_format":"wav","duration_seconds":12}]}]}}]}"#, cold, #"{"refreshing":false,"sections":[{"key":"popular_albums","content":{"shape":"shelf","shelf":{"type":"albums","source":"local","items":[{"kind":"album","title":"Hot album","in_library":true,"local_id":"hot"}]}}}]}"#).link(name: "TV") { _ in }
        let order: [HomeShelf] = [.popular, .tracks, .mixes]
        let board = try await session.homePicks(order)
        let cursor = try XCTUnwrap(board.continuation(.tracks))
        let paged = try await board.appending(.tracks, expected: cursor, page: cursor.load(session))
        let mixes = try await XCTUnwrap(paged.discoverBuild).settled(session) { _ in }
        let partial = paged.replacing(mixes, keepUnavailable: true)
        XCTAssertNil(partial.discoverBuild)
        XCTAssertEqual(partial.visible, [.tracks, .mixes])
        let chart = try await XCTUnwrap(partial.homeBuild).settled(session) { _ in }
        let full = partial.replacing(chart, keepUnavailable: true)
        XCTAssertNil(full.homeBuild)
        XCTAssertEqual(full.visible, order)
        XCTAssertEqual(full.picks.map { $0.pin.key }, ["hot", "a", "b", "c", "daily-1"])
        XCTAssertEqual(calls.suffix(3).compactMap { $0.url?.lastPathComponent }, ["discover", "home", "home"])
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testHomeBuildFailurePreservesRowsAndFinalEmptyClearsThem() async throws {
        let cold = #"{"refreshing":true,"sections":[]}"#
        let session = try await fixture(providers, challenge, token, #"{"refreshing":false,"sections":[{"key":"popular_albums","content":{"shape":"shelf","shelf":{"type":"albums","source":"local","items":[{"kind":"album","title":"Hot album","in_library":true,"local_id":"hot"}]}}}]}"#, cold, #"{"sections":[]}"#, cold,
                                        #"{"refreshing":false,"sections":[]}"#).link(name: "TV") { _ in }
        let rows: [HomeShelf] = [.popular]
        let initial = try await session.homePicks(rows)
        let updating = try await initial.replacing(session.homePicks(rows), keepUnavailable: true)
        XCTAssertEqual(updating.picks.first?.pin.key, "hot")
        let failure = try await XCTUnwrap(updating.homeBuild).settled(session) { _ in }
        let failed = updating.replacing(failure, keepUnavailable: true)
        XCTAssertEqual(failed.unavailable, rows)
        XCTAssertEqual(failed.picks.first?.pin.key, "hot")
        XCTAssertNil(failed.homeBuild)
        let retry = try await failed.replacing(session.homePicks(failed.unavailable), keepUnavailable: true)
        let saved = try await XCTUnwrap(retry.homeBuild).settled(session) { _ in }
        let done = retry.replacing(saved, keepUnavailable: true)
        XCTAssertTrue(done.unavailable.isEmpty && done.picks.isEmpty)
    }

    func testHomeBuildSkipsLocalAndHeadingOnlyRowsAndStopsOnTimeout() async throws {
        let cold = #"{"refreshing":true,"sections":[]}"#
        let session = try await fixture(providers, challenge, token, cold, cold, cold, cold, cold, cold, cold)
            .link(name: "TV") { _ in }
        let local = try await session.homePicks([.added, .listens, .genres], headings: [.genres])
        XCTAssertNil(local.homeBuild)
        let board = try await session.homePicks([.top, .genres])
        let failure = try await XCTUnwrap(board.homeBuild).settled(session) { _ in }
        XCTAssertEqual(failure.unavailable, [.top, .genres])
        XCTAssertEqual(calls.count, 10)
    }

    func testHomeHistorySharesItsRequestAndSurvivesTrackPaging() async throws {
        let doc = boardHistory.replacingOccurrences(of: "No ID", with: "Song &")
            .replacingOccurrences(of: #""kind":"track""#, with: #""kind":"track","local_album_id":"album","album_name":"Album""#)
        let session = try await fixture(providers, challenge, token, doc, boardFirst, boardTracks,
                                        boardExternal, boardFirst).link(name: "TV") { _ in }
        let rows: [HomeShelf] = [.listens, .played, .tracks]
        let result = try await session.homePicks(rows)
        XCTAssertEqual(result.visible, rows)
        XCTAssertEqual(result.picks.map { $0.pin.key }, ["album", "a"])
        XCTAssertEqual(result.history?.listens.map { $0.title }, ["Song &", "Song &"])
        XCTAssertEqual(calls.count, 5)
        XCTAssertEqual(calls[3].url?.path, "/dn/api/v3/home")
        let cursor = try XCTUnwrap(result.continuation(.tracks))
        let next = try await result.appending(.tracks, expected: cursor, page: cursor.load(session))
        for request in calls.dropFirst(4) {
            let query = try XCTUnwrap(request.url?.query)
            XCTAssertTrue(query.contains("sort=title") && query.contains("order=asc"))
            XCTAssertFalse(query.contains("favorites"))
        }
        XCTAssertTrue(calls.last?.url?.query?.contains("after=next%2B1") == true)
        XCTAssertEqual(next.picks.map { $0.pin.key }, ["album", "a", "b", "c"])
        XCTAssertTrue(next.songs(.played).isEmpty)
        XCTAssertTrue(next.songs(.listens).isEmpty)
        XCTAssertEqual(next.songs(.tracks).map { $0.id }, ["a", "b", "c"])
        XCTAssertEqual(result.history?.listens, next.history?.listens)
        XCTAssertNil(next.continuation(.tracks))
        let hidden = try await next.replacing(session.homePicks([.listens]))
        XCTAssertTrue(try XCTUnwrap(hidden.history).listens.isEmpty)
        XCTAssertEqual(try XCTUnwrap(hidden.history).note, "Listening history is unavailable on this server.")
        XCTAssertEqual(next.picks.map { $0.pin.id }, hidden.picks.map { $0.pin.id })
        let refresh = try await next.replacing(session.homePicks([.tracks]))
        XCTAssertEqual(refresh.history?.listens, result.history?.listens)
    }

    func testLibraryLayoutIsIndependentByListenerAndPage() throws {
        let suite = UUID().uuidString
        let prefs = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { prefs.removePersistentDomain(forName: suite) }
        let first = HomeStorage(defaults: prefs, key: "first")
        let second = HomeStorage(defaults: prefs, key: "second")
        let defaults = first.library()
        XCTAssertEqual(defaults.display(.albums, tv: false).width, 2)
        XCTAssertEqual(defaults.display(.albums, tv: true).capacity, 5)
        XCTAssertFalse(defaults.visible.contains(.genres))
        var layout = LibraryLayout(order: "albums,future,tracks,tracks")
        layout.move(.tracks, by: -1)
        layout.toggle(.genres)
        var style = layout.display(.albums, tv: false)
        style.resize(4)
        layout.style(.tracks, style)
        first.saveLibrary(layout, replacing: defaults)
        XCTAssertEqual(layout.order, "tracks,future,albums,genres")
        XCTAssertEqual(first.library(), layout)
        XCTAssertEqual(second.library(), defaults)
        XCTAssertEqual(first.discover().order, DiscoverLayout().order)
        XCTAssertEqual(LibraryLayout(order: "unknown"), defaults)
    }

    func testLibraryAddedSortAndFavoriteContinuation() async throws {
        let session = try await fixture(providers, challenge, token, boardAlbums, boardFirst).link(name: "TV") { _ in }
        let albums = try await session.librarySection(.added)
        XCTAssertEqual(albums.picks.first?.pin.key, "album")
        let url = try XCTUnwrap(calls.last?.url)
        XCTAssertEqual(url.path, "/dn/api/v3/library/albums")
        XCTAssertTrue(url.query?.contains("sort=date_added") == true)
        XCTAssertTrue(url.query?.contains("order=desc") == true)
        let page = try await session.librarySection(.favorites)
        XCTAssertTrue(calls.last?.url?.query?.contains("favorites=true") == true)
        XCTAssertEqual(page.songs.first?.pin, page.picks.first?.pin)
        XCTAssertNotNil(page.next)
    }

    func testDownloadedFiltersRespectNestedRatingsAndConfirmedParentMatches() async throws {
        let api = try await fixture(providers, challenge, token, boardTracks).link(name: "TV") { _ in }
        let saved = try await api.tracks(favorites: false).items
        let marks = try FeedbackLedger().editing("a", .favorite, 1).editing("a", .rating, 5).editing("b", .rating, 2)
        var group = SmartRules(any: true, extras: [.exactRating: "5"])
        group.filter.rating = 2
        group.filter.atMost = true
        var songs = FilteredSection()
        songs.name = "Rock"
        songs.query = "gUeSt"
        songs.rules.groups = [group]
        songs.rules.filter.sort = .album
        var artist = FilteredSection()
        artist.name = "Band"
        artist.kind = .artists
        let source = try XCTUnwrap(DownloadCollection(artist))
        var index = DownloadIndex()
        index.policy.sources = [source]
        index.excluded = ["a"]
        index.members[source.id] = ["b","missing","b","c","a"]
        let disk = DownloadedLibrary(saved, index: index, feedback: marks)
        let result = try XCTUnwrap(disk.filtered(songs))
        XCTAssertEqual(result.songs().map(\.id), ["b","a"])
        XCTAssertEqual(result.preview(1).first?.pin.key, "b")
        songs.favoritesOnly = true
        XCTAssertEqual(disk.filtered(songs)?.songs().map(\.id), ["a"])
        songs.query = "other"
        XCTAssertEqual(disk.filtered(songs)?.count, 0)
        XCTAssertEqual(disk.filtered(artist)?.songs().map(\.id), ["b","c"])
        songs.query = ""
        songs.favoritesOnly = false
        songs.rules = SmartRules(extras: [.notGenre: "jazz"])
        XCTAssertEqual(disk.filtered(songs)?.songs().map(\.id), ["a","b"])
        songs.rules = SmartRules(extras: [.notFavorite: "true"])
        XCTAssertEqual(disk.filtered(songs)?.count, 0)
        songs.rules = SmartRules()
        songs.rules.filter.encoding = .lossless
        XCTAssertTrue(try XCTUnwrap(disk.filtered(songs)).note.contains("Keep offline"))
        XCTAssertEqual(DownloadedLibrary(saved, index: nil, feedback: marks).filtered(artist)?.count, 0)
    }

    func testDownloadedLibraryFromPersistedTracks() async throws {
        let session = try await fixture(providers, challenge, token, boardTracks).link(name: "TV") { _ in }
        let songs = try await session.tracks(favorites: false).items
        let saved = try JSONDecoder().decode([Track].self, from: JSONEncoder().encode(songs))
        XCTAssertEqual(saved, songs)
        var index = DownloadIndex()
        let list = try XCTUnwrap(DownloadCollection(Pin(.playlist, "p", "Playlist")))
        index.policy.sources = [list]
        index.members[list.id] = ["a", "missing", "b", "a"]
        let marks = try FeedbackLedger().editing("a", .favorite, 1)
        let library = DownloadedLibrary(saved + saved.prefix(1), index: index, feedback: marks)
        XCTAssertEqual(library.contents(.artists).picks.map(\.pin.title), ["Band", "Band"])
        XCTAssertEqual(library.contents(.genres).count, 2)
        XCTAssertEqual(library.contents(.added).picks.map { $0.tracks.map(\.id) }, [["b", "a"]])
        XCTAssertEqual(library.contents(.favorites).songs.map(\.id), ["a"])
        XCTAssertEqual(library.contents(.playlists).picks.first?.tracks.map(\.id), ["a", "b", "a"])
        XCTAssertEqual(library.contents(.tracks).count, 3)
    }

    func testRecentTimesUseServerOffsetAndKeepRepeatedPlaysInOrder() async throws {
        let doc = #"""
        {"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{"type":"tracks","source":"local","items":[
            {"kind":"track","title":"One","artist_name":"Unit","album_name":"Album","local_album_id":"album","listened_at":"2026-12-15T22:14:32.901+09:00"},
            {"kind":"track","title":"One","artist_name":"Unit","album_name":"Album","local_album_id":"album","listened_at":"2026-12-15T13:10:00Z"},
            {"kind":"track","title":"Two","listened_at":"2026-02-31T04:00:00Z"},
            {"kind":"track","title":"Three","listened_at":"2026-12-15T12:00:00"},
            {"kind":"track","title":"Four","listened_at":"not a date"},
            {"kind":"track","title":"Five"}]}}}]}
        """#
        let api = try await fixture(providers, challenge, token, doc, doc).link(name: "TV") { _ in }
        let rows = try await api.librarySection(.played).listens
        XCTAssertEqual(rows.map { $0.playedAt?.timeIntervalSince1970 }, [1797340472, 1797340200, nil, nil, nil, nil])
        XCTAssertEqual(rows.first?.detail, "Unit · Album")
        let home = try await api.homeBoard([.listens, .played])
        XCTAssertEqual(rows, home.history?.listens)
        XCTAssertNil(home.albumHistory)
        XCTAssertEqual(home.picks.map { $0.pin.key }, ["album"])
    }

    func testHistoryRequiresUniqueLocalRecordingEvenOnLaterPages() async throws {
        let api = try await fixture(providers, challenge, token, boardHistory, boardFirst, boardSame,
                                    boardFirst, boardAmbiguous, boardExternal).link(name: "TV") { _ in }
        let page = try await api.librarySection(.played)
        XCTAssertFalse(try XCTUnwrap(page.listens.last).canShowActions)
        XCTAssertTrue(try XCTUnwrap(page.listens.first).canShowActions)
        let missing = try await api.findListen(XCTUnwrap(page.listens.last))
        XCTAssertNil(missing.track)
        XCTAssertEqual(calls.count, 4)
        let listen = try XCTUnwrap(page.listens.first)
        let unique = try await api.findListen(listen)
        XCTAssertEqual(unique.track?.id, "a")
        XCTAssertTrue(calls.last?.url?.query?.contains("after=next%2B1") == true)
        let ambiguous = try await api.findListen(listen)
        XCTAssertNil(ambiguous.track)
        let external = try await api.librarySection(.played)
        XCTAssertTrue(external.listens.isEmpty)
    }
}

private let boardA = #"{"id":"a","title":"Song &","artist_name":"Guest","artist_id":"guest","album_artist_name":"Band","album_artist_id":"one","album_id":"album","album_title":"Album","disc_number":1,"track_number":2,"date_added":120,"genre":"Rock","recording_mbid":"5e23baec-7626-4d0f-a73a-5a41d51ceb74"}"#
private let boardB = #"{"id":"b","title":"Song &","artist_name":"Guest","artist_id":"guest","album_artist_name":"Band","album_artist_id":"one","album_id":"album","album_title":"Album","disc_number":1,"track_number":1,"date_added":120,"genre":"rock","recording_mbid":"5e23baec-7626-4d0f-a73a-5a41d51ceb74"}"#
private let boardC = #"{"id":"c","title":"Song &","artist_name":"Guest","artist_id":"guest","album_artist_name":"Band","album_artist_id":"two","album_id":"old","album_title":"Album","disc_number":1,"track_number":2,"date_added":null,"genre":null,"recording_mbid":"5e23baec-7626-4d0f-a73a-5a41d51ceb74"}"#
private let boardHistory = #"{"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{"type":"tracks","source":"local","items":[{"kind":"track","title":"Song &","artist_name":"Guest","musicbrainz_id":"5E23BAEC-7626-4D0F-A73A-5A41D51CEB74"},{"kind":"track","title":"No ID"}]}}}]}"#
private let boardExternal = boardHistory.replacingOccurrences(of: "local", with: "external")
private let boardTracks = #"{"items":[\#(boardA),\#(boardB),\#(boardC)]}"#
private let boardFirst = #"{"items":[\#(boardA)],"next":"next+1"}"#
private let boardSame = #"{"items":[\#(boardA)]}"#
private let boardAmbiguous = #"{"items":[\#(boardB)]}"#
private let boardAlbums = #"{"items":[{"id":"album","title":"Album","artist_name":"Band"}]}"#
