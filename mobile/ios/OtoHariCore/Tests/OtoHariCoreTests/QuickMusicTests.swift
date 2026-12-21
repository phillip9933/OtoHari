import XCTest
@testable import OtoHariCore

final class QuickMusicClientTests: ClientFixture {
    func testDiscoverUsesTheSameLocalizedShelfNamesAsHome() {
        var named = DiscoverLayout()
        named.rename(.topPicks, "Picks for me")
        for block in DiscoverBlock.allCases {
            XCTAssertNotEqual(block.label(.en), block.label(.ja), block.rawValue)
            guard let shelf = block.preview ?? block.recommendation else { continue }
            for language in AppLanguage.allCases {
                XCTAssertEqual(shelf.label(language), block.label(language), block.rawValue)
            }
        }
        XCTAssertEqual(named.label(.topPicks, .ja), "Picks for me")
    }

    func testWeeklyReviewIsAnInteractivePanelOnly() async throws {
        let session = try await fixture(providers, challenge, token).link(name: "TV") { _ in }
        let home = HomeLayout()
        let discover = try XCTUnwrap(QuickMusic.shortcuts(home).first { $0.title == "Discover" }?.folder)
        let remote = try await discover.load(session, layout: home, includeSamples: true)
        let car = try await discover.load(session, layout: home)
        let review = try XCTUnwrap(remote.first { $0.title == "Weekly picks" })
        XCTAssertEqual(review.folder?.screen, .weeklyPicks)
        XCTAssertNil(review.selection)
        XCTAssertEqual(car.map(\.title), remote.filter { $0.title != review.title }.map(\.title))
    }

    func testPinnedMixFollowsTodaysTitleWhenReturningToHomePins() async throws {
        let discover = """
        {"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[
            {"id":"daily-1","name":"Evening","tracks":[{"local_track_id":"1","title":"Evening song"}]}
        ]}}]}
        """
        let session = try await fixture(providers, challenge, token, discover).link(name: "TV") { _ in }
        let old = Pin(.mix, "daily-1", "Morning")
        var home = HomeLayout(pins: [old])
        let rows = try await QuickMusic.pins.load(session, layout: home, includeSamples: true)
        let folder = try XCTUnwrap(rows.first?.folder)
        var history = QuickHistory()
        history.open(.pins, rows: rows)
        let result = try await folder.read(session, layout: home, includeSamples: true)
        home.refreshDailyMixes(result.picks, opened: result.opened)
        history.open(folder, rows: result.rows, opened: result.opened)
        XCTAssertEqual(history.current.title, "Evening")
        XCTAssertTrue(history.back())
        XCTAssertEqual(history.current.visibleRows(home.pins).first?.title, "Evening")
        home.toggle(old)
        XCTAssertTrue(history.current.visibleRows(home.pins).isEmpty)
    }

    func testPinWindowsReadCurrentHomeAndClampFocus() async throws {
        let session = try await fixture(providers, challenge, token).link(name: "TV") { _ in }
        let pins = (1...5).map { Pin(.playlist, String($0), "Playlist \($0)") }
        var home = HomeLayout(pins: pins)
        let first = try await QuickMusic.pins.load(session, layout: home, limit: 3, includeSamples: true)
        let more = try XCTUnwrap(first.last?.folder)
        var history = QuickHistory()
        history.open(.pins, rows: first)
        history.open(more, rows: try await more.load(session, layout: home, limit: 3, includeSamples: true))
        history.remember(.row(2))
        home.toggle(pins[0])
        let rows = history.current.visibleRows(home.pins, limit: 3)
        XCTAssertEqual(rows.map(\.title), ["Playlist 4", "Playlist 5"])
        XCTAssertEqual(history.current.destination(rows, station: false), .row(1))
        XCTAssertEqual(history.current.destination(history.current.visibleRows([], limit: 3), station: false), .back)
        XCTAssertTrue(history.back())
        XCTAssertEqual(history.current.visibleRows(home.pins, limit: 3).map(\.title), ["Playlist 2", "Playlist 3", "More"])
    }

    func testUnconfiguredPhonePromotesTopPicksWithoutEditingTheBoard() {
        let guide = DiscoverGuide(title: "Picks", items: [], block: .topPicks)
        let plain = DiscoverLayout()
        let custom = DiscoverLayout(order: "suggestions")
        XCTAssertEqual(plain.rows([], [guide], phone: true).map { $0.block }, [.topPicks])
        XCTAssertEqual(plain.rows([], [guide]).map { $0.block }, [.suggestions])
        XCTAssertEqual(custom.rows([], [guide], phone: true).map { $0.block }, [.suggestions])
    }

    func testSoundMixUsesTheChosenSeedAndPreviewsOnlyFreshSongs() async throws {
        let seed = Track(id: "seed", title: "Starting song", artistName: "Band", albumId: "", albumTitle: "")
        let home = HomeLayout(recent: false, shelves: [.byEar])
        let matches = #"""
        {"tracks":[{"track_id":"seed","title":"Repeat"},
            {"track_id":"one","title":"First","artist_name":"Band"},
            {"track_id":"two","title":"Second","artist_name":"Band"},
            {"track_id":"three","title":"Third","artist_name":"Other"},
            {"track_id":"one","title":"Duplicate"}]}
        """#
        let session = try await fixture(providers, challenge, token, matches, #"{"tracks":[]}"#).link(name: "TV") { _ in }
        let byEar = try XCTUnwrap(QuickMusic.shortcuts(home).first?.folder)
        let rows = try await byEar.load(session, layout: home, playing: seed, includeSamples: true)
        XCTAssertEqual(rows.first?.exploreLabel, "Sound mix")
        let patterns = try await XCTUnwrap(rows.first?.explore).load(session, layout: home)
        XCTAssertEqual(patterns.map(\.title), SoundPattern.allCases.map(\.label))
        XCTAssertEqual(patterns.map(\.detail), SoundPattern.allCases.map(\.hint))
        XCTAssertEqual(calls.count, 3)
        let route = try XCTUnwrap(patterns.first { $0.title == "Artist rotation" }?.folder)
        let preview = try await route.load(session, layout: home)
        XCTAssertEqual(preview.map(\.title), ["Start mix", "First", "Third", "Second"])
        XCTAssertTrue(route.completeTracks(preview).isEmpty)
        let start = try XCTUnwrap(preview.first?.selection)
        XCTAssertTrue(start.startsMix)
        XCTAssertEqual(start.song.id, "seed")
        XCTAssertEqual(start.station?.pattern, .artists)
        let third = try XCTUnwrap(preview.first { $0.title == "Third" }?.selection)
        XCTAssertEqual(unqueuedMixTracks(start.tracks, queue: [seed, third.song]).map(\.id), ["one", "two"])
        XCTAssertTrue(unqueuedMixTracks(start.tracks, queue: start.tracks).isEmpty)
        XCTAssertEqual(third.index, 2)
        XCTAssertFalse(third.startsMix)
        XCTAssertEqual(third.station, start.station)
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/library/tracks/seed/similar") == true)
        let empty = try await route.load(session, layout: home)
        XCTAssertTrue(empty.isEmpty)
    }

    func testArtworkBackRestoresTheOpeningActionWithFallbackForStations() {
        let rated = Track(id: "song", title: "Old", artistName: "Artist", albumId: "a", albumTitle: "Album")
        let routes: [(ArtworkPane, ArtworkPane.Action)] = [
            (.timer, .timer), (.browser, .browser), (.suggestions, .suggestions),
            (.lyrics, .lyrics), (.savedQueues, .savedQueues), (.rating(rated), .rating)
        ]
        for (tool, button) in routes {
            XCTAssertEqual(tool.back().focus(station: false), button)
            XCTAssertEqual(tool.back().focus(station: true), button == .suggestions ? nil : button)
            XCTAssertEqual(tool.back().back(), .display)
        }
        XCTAssertNil(ArtworkPane.controls(nil).focus(station: false))
    }

    func testPlaylistKeepsOccurrencesAndReturnsToOriginalArtworkSurface() {
        let first = Track(id: "one", title: "One", artistName: "Artist", albumId: "a", albumTitle: "Album")
        let next = Track(id: "two", title: "Two", artistName: "Artist", albumId: "b", albumTitle: "Album")
        var selection = [first, next, first]
        let current = ArtworkPane.playlist([selection[0]], from: .current)
        let browser = ArtworkPane.playlist(selection, from: .browser)
        let saved = ArtworkPane.playlist(selection, from: .savedQueues)
        selection.removeFirst()
        XCTAssertEqual(current, .playlist([first], from: .current))
        XCTAssertEqual(current.back().focus(station: true), .playlist)
        XCTAssertEqual(browser, .playlist([first, next, first], from: .browser))
        XCTAssertEqual(browser.back(), .browser)
        XCTAssertEqual(saved, .playlist([first, next, first], from: .savedQueues))
        XCTAssertEqual(saved.back(), .savedQueues)
    }

    private var shortcutsLayout: HomeLayout {
        HomeLayout(pins: [Pin(.playlist, "list", "Music")], shelves: [.rated, .mixes])
    }

    private var milestones: String { #"{"sections":[{"key":"anniversaries","content":{"shape":"shelf","shelf":{"title":"Jubilæer","items":[{"kind":"album","title":"Milestone record","artist_name":"Band","in_library":true,"local_id":"record01"},{"kind":"album","title":"Repeat","local_id":"record01"},{"kind":"album","title":"Unavailable","in_library":false,"local_id":"other"},{"kind":"album","title":"External"}]}}}]}"# }

    func testAnniversaryRemoteDefersModernHomeUntilOpeningTheShelf() async throws {
        let session = try await fixture(providers, challenge, token, #"{"sections":[]}"#, milestones,
            #"{"items":[{"id":"birthday","title":"Song","artist_name":"Band","album_title":"Album","album_id":"record01"}]}"#).link(name: "TV") { _ in }
        let imported = try XCTUnwrap(EarlierDiscover(#"{"modern":true,"hidden":[],"sections":[{"id":"discover-anniversaries","title":"Birthdays"}]}"#, current: DiscoverLayout()))
        let order = imported.layout
        XCTAssertTrue(order.needsAnniversaries([]))
        let home = shortcutsLayout
        let discover = try XCTUnwrap(QuickMusic.shortcuts(home).first { $0.title == "Discover" }?.folder)
        let menu = try await discover.load(session, layout: home, discover: order)
        let sections = try await XCTUnwrap(menu.first?.folder).load(session, layout: home)
        XCTAssertEqual(sections.map(\.title), ["Birthdays"])
        XCTAssertEqual(calls.count, 4)
        XCTAssertTrue(calls.last!.url!.path.hasSuffix("/api/v3/discover"))
        let albums = try await XCTUnwrap(sections.first?.folder).load(session, layout: home)
        XCTAssertEqual(albums.map(\.title), ["Milestone record"])
        XCTAssertTrue(calls.last!.url!.path.hasSuffix("/api/v3/home"))
        let result = try await XCTUnwrap(albums.first?.folder).load(session, layout: home)
        XCTAssertEqual(result.first?.selection?.song.id, "birthday")
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("album_id=record01"))
    }

    func testAnniversaryModernDoesNotHideOtherResultsOrOverrideExplicitLayout() async throws {
        let session = try await fixture(providers, challenge, token, "{}", milestones).link(name: "TV") { _ in }
        var order = DiscoverLayout(order: "genre_list,anniversaries,preview_week")
        let picks = [Pick(Pin(.album, "other", "Other"), "Milestone anniversaries"), Pick(Pin(.genre, "g", "Jazz"), "Genres")]
        XCTAssertTrue(order.needsAnniversaries(picks))
        let failure = try await session.homeBoard([.anniversaries])
        XCTAssertEqual(failure.unavailable, [.anniversaries])
        XCTAssertEqual(order.rows(picks, [], extras: failure).map(\.title), ["Genres", "This week"])
        let retried = try await failure.replacing(session.homeBoard(failure.unavailable))
        let rows = order.rows(picks, [], extras: retried)
        XCTAssertEqual(order.sections, rows.map(\.block))
        XCTAssertEqual(rows.first { $0.block == .anniversaries }?.rows.first?.pin.key, "record01")
        order.toggle(.anniversaries)
        XCTAssertFalse(order.rows(picks, [], extras: retried).contains { $0.block == .anniversaries })
    }

    func testAnniversaryLegacyUsesStableKeyAndNeverLeaksIntoOtherGroups() async throws {
        let session = try await fixture(providers, challenge, token, milestones, milestones).link(name: "TV") { _ in }
        let home = shortcutsLayout
        let order = DiscoverLayout(order: "from_your_shelves,anniversaries")
        let page = try await BrowseSource(.discover).load(session, layout: home)
        XCTAssertFalse(order.needsAnniversaries(page.picks))
        XCTAssertEqual(order.rows(page.picks, page.guides).flatMap(\.rows).map(\.pin.key), ["record01"])
        var hidden = order
        hidden.toggle(.anniversaries)
        hidden.toggle(.suggestions)
        XCTAssertTrue(hidden.rows(page.picks, page.guides).isEmpty)
        XCTAssertFalse(hidden.needsAnniversaries([]))
        let discover = try XCTUnwrap(QuickMusic.shortcuts(home).first { $0.title == "Discover" }?.folder)
        let menu = try await discover.load(session, layout: home, discover: order)
        let sections = try await XCTUnwrap(menu.first?.folder).load(session, layout: home)
        let albums = try await XCTUnwrap(sections.first?.folder).load(session, layout: home)
        XCTAssertEqual(albums.map(\.title), ["Milestone record"])
        XCTAssertTrue(calls.suffix(2).allSatisfy { $0.url!.path.hasSuffix("/api/v3/discover") })
    }

    func testRemoteLibraryFollowsDeviceOrderFiltersAndArtistRadio() async throws {
        let id = "11111111-1111-4111-8111-111111111111"
        let session = try await fixture(providers, challenge, token,
            #"{"items":[{"id":"guest","name":"Band","artist_mbid":"\#(id)"}]}"#,
            #"{"tracks":[{"in_library":true,"local_file_id":"radio-song"}]}"#).link(name: "TV") { _ in }
        var saved = FilteredSection()
        saved.name = "Guests"
        saved.kind = .artists
        saved.scope = .contributors
        saved.query = "Band"
        saved.library?.after = 1
        var hidden = FilteredSection()
        hidden.name = "Hidden"
        hidden.library = nil
        var last = FilteredSection()
        last.name = "Last"
        last.library?.after = 8
        let rows = try await QuickMusic.library.load(session, layout: shortcutsLayout,
            filters: [saved, hidden, last], libraryLayout: LibraryLayout(order: "playlists,tracks"))
        XCTAssertEqual(rows.map(\.title), ["Playlists", "Guests", "Tracks", "Last", "Other sections"])
        let extras = try await XCTUnwrap(rows.last?.folder).load(session, layout: shortcutsLayout)
        XCTAssertTrue(extras.contains { $0.title == "Artists" })
        XCTAssertFalse(extras.contains { $0.title == "Tracks" })
        XCTAssertEqual(calls.count, 3)
        let artists = try await XCTUnwrap(rows[1].folder).load(session, layout: shortcutsLayout)
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("scope=contributors") == true)
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("q=Band") == true)
        let options = try await XCTUnwrap(artists.first?.explore).load(session, layout: shortcutsLayout)
        XCTAssertEqual(options.map(\.title), ArtistSection.allCases.map(\.rawValue) + ["Artist radio"])
        XCTAssertEqual(options.first?.homePin?.key, "guest")
        let radioPin = try XCTUnwrap(options.last?.homePin)
        XCTAssertEqual(radioPin.key, "artist:" + id)
        XCTAssertEqual(calls.count, 4)
        let radio = try await XCTUnwrap(options.last?.folder).load(session, layout: shortcutsLayout)
        XCTAssertEqual(radio.first?.selection?.station, Station(radio: radioPin))
        XCTAssertEqual(radio.first?.selection?.song.id, "radio-song")
    }

    func testRemoteExplorePreservesOccurrenceCursorAndActionFocus() async throws {
        let s = #"{"id":"s","title":"Song","artist_name":"Band","album_title":"Album","album_id":"a"}"#
        let session = try await fixture(providers, challenge, token,
            #"{"items":[\#(s),\#(s)],"next":"more"}"#).link(name: "TV") { _ in }
        let search = QuickMusic.search("Song")
        let rows = try await search.load(session, layout: shortcutsLayout)
        var history = QuickHistory()
        history.open(search, rows: rows)
        history.remember(.explore(1))
        for index in 0...1 {
            let detail = try XCTUnwrap(rows[index].explore)
            let actions = try await detail.load(session, layout: shortcutsLayout)
            let play = try XCTUnwrap(actions.first)
            XCTAssertEqual(play.title, "Play from here")
            XCTAssertEqual(play.selection?.tracks.count, 2)
            XCTAssertEqual(play.selection?.index, index)
            XCTAssertEqual(play.selection?.next?.cursor, "more")
            XCTAssertEqual(play.homePin?.key, "s")
            XCTAssertNil(play.explore)
            XCTAssertNil(detail.pagedStart(actions))
            XCTAssertTrue(detail.completeTracks(actions).isEmpty)
            XCTAssertEqual(actions.first { $0.title == "Album" }?.homePin?.key, "a")
            history.open(detail, rows: actions)
            XCTAssertTrue(history.back())
        }
        XCTAssertEqual(history.current.destination(rows, station: true), .explore(1))
        XCTAssertEqual(history.current.destination(Array(rows.suffix(1)), station: false), .row(0))
        XCTAssertEqual(calls.count, 4)
    }

    func testAppearancesSkipEmptyCompilationsButKeepTheAlbumCursor() async throws {
        let session = try await fixture(providers, challenge, token,
            #"{"items":[{"id":"artist","name":"Group"}]}"#,
            #"{"items":[{"id":"other","title":"Various","artist_name":"VA"}],"next":"p2"}"#,
            #"{"items":[]}"#, #"{"items":[{"id":"a","title":"Collection","artist_name":"VA"}]}"#,
            #"{"items":[{"id":"guest","title":"Song","artist_name":"Band","album_title":"Album","album_id":"a"}]}"#
        ).link(name: "TV") { _ in }
        let artists = try await QuickMusic.search("Group", in: .artists).load(session, layout: shortcutsLayout)
        let actions = try await XCTUnwrap(artists.first?.explore).load(session, layout: shortcutsLayout)
        XCTAssertFalse(actions.contains { $0.title == "Artist radio" })
        let folder = try XCTUnwrap(actions.first { $0.title == "Appears on" }?.folder)
        let empty = try await folder.load(session, layout: shortcutsLayout)
        XCTAssertEqual(empty.map(\.title), ["More"])
        let match = try await XCTUnwrap(empty.first?.folder).load(session, layout: shortcutsLayout)
        XCTAssertEqual(match.first?.selection?.song.id, "guest")
        XCTAssertNil(match.first?.selection?.next)
        XCTAssertTrue(calls[6].url?.absoluteString.contains("after=p2") == true)
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("artist_id=artist") == true)
    }

    func testExplorePlayingSongKeepsDistinctLocalIdentitiesAndRadioContext() async throws {
        var song = Track(id: "t", title: "Song", artistName: "Guest", albumId: "release", albumTitle: "Record")
        song.artistId = "singer"
        song.albumArtistId = "band"
        song.albumArtistName = "Band"
        let tracks = #"{"items":[{"id":"hit","title":"Song","artist_name":"Band","album_title":"Album","album_id":"release"}]}"#
        let radio = #"{"tracks":[{"in_library":true,"local_file_id":"on-air"}]}"#
        let session = try await fixture(providers, challenge, token, tracks, tracks, tracks, radio).link(name: "TV") { _ in }
        func open(_ rows: [QuickRow], _ title: String) async throws -> [QuickRow] {
            try await XCTUnwrap(rows.first { $0.title == title }?.folder).load(session, layout: shortcutsLayout)
        }
        let root = QuickMusic.fromSong(song)
        XCTAssertEqual(root.homePin?.directTrack, song)
        let routes = try XCTUnwrap(root.folder)
        song.artistId = "changed"
        let choices = try await routes.load(session, layout: shortcutsLayout)
        XCTAssertEqual(choices.map(\.title), ["Album", "Artist", "Album artist", "Similar songs", "Song radio", "Radio by sound", "Sound mix"])
        let pins = choices.compactMap(\.homePin)
        XCTAssertEqual(pins.map(\.key), ["release", "singer", "band", "t", "track:t", "sound:t"])
        var saved = shortcutsLayout
        for pin in pins { saved.toggle(pin) }
        XCTAssertTrue(pins.allSatisfy { saved.contains($0) })
        saved.toggle(try XCTUnwrap(pins.last))
        XCTAssertTrue(pins.dropLast().allSatisfy { saved.contains($0) })
        let guest = try await open(choices, "Artist")
        let band = try await open(choices, "Album artist")
        XCTAssertEqual(calls.count, 3)
        XCTAssertEqual(guest.map(\.title), ArtistSection.allCases.map(\.rawValue))
        let album = try await open(choices, "Album")
        XCTAssertEqual(album.first?.selection?.song.id, "hit")
        _ = try await open(guest, "Songs")
        _ = try await open(band, "Rated")
        XCTAssertTrue(calls[3].url!.absoluteString.contains("album_id=release"))
        XCTAssertTrue(calls[4].url!.absoluteString.contains("artist_id=singer"))
        XCTAssertTrue(calls[5].url!.absoluteString.contains("artist_id=band"))
        let broadcast = try await open(choices, "Radio by sound")
        XCTAssertEqual(broadcast.first?.selection?.station?.label, "Radio by sound · Song")
        XCTAssertEqual(broadcast.first?.selection?.song.id, "on-air")
    }

    func testExploreSkipsDuplicateAndMissingIdentities() async throws {
        var song = Track(id: "s", title: "One", artistName: "Band", albumId: "", albumTitle: "")
        song.artistId = "band"
        song.albumArtistId = "band"
        let session = try await fixture(providers, challenge, token).link(name: "TV") { _ in }
        let routes = try await XCTUnwrap(QuickMusic.fromSong(song).folder).load(session, layout: shortcutsLayout)
        XCTAssertEqual(routes.map(\.title), ["Artist", "Look up credits", "Similar songs", "Song radio", "Radio by sound", "Sound mix"])
        XCTAssertEqual(calls.count, 3)
    }

    func testLookupFindsCreditsAndDistinctStationsOnlyOnDemand() async throws {
        let page = #"{"items":[{"id":"song","title":"Song","artist_id":"lead","artist_name":"Guest","album_artist_id":"group","album_artist_name":"Band","artist_mbid":"11111111-1111-4111-8111-111111111111","release_group_mbid":"22222222-2222-4222-8222-222222222222","genre":"Neo Soul","album_id":"album","album_title":"Album"}]}"#
        let session = try await fixture(providers, challenge, token, page, page).link(name: "TV") { _ in }
        func lookup(_ id: String) async throws -> QuickMusic {
            let song = Track(id: id, title: "Song", artistName: "Guest", albumId: "", albumTitle: "")
            let rows = try await XCTUnwrap(QuickMusic.fromSong(song).folder).load(session, layout: shortcutsLayout)
            return try XCTUnwrap(rows.first { $0.title == "Look up credits" }?.folder)
        }
        let route = try await lookup("song")
        XCTAssertEqual(calls.count, 3)
        let choices = try await route.load(session, layout: shortcutsLayout)
        XCTAssertEqual(choices.map(\.title), ["Album", "Artist", "Album artist", "Genre", "Album radio", "Artist radio", "Genre radio"])
        XCTAssertEqual(choices.compactMap { $0.homePin?.key }, ["album", "lead", "group", "Neo Soul",
            "album:22222222-2222-4222-8222-222222222222", "artist:11111111-1111-4111-8111-111111111111", "genre:Neo Soul"])
        XCTAssertNil(choices[2].homePin?.libraryRadio)
        let missing = try await lookup("missing").load(session, layout: shortcutsLayout)
        XCTAssertTrue(missing.isEmpty)
    }

    private var pickHistory: String {
        """
        {"items":[{"week_start_at":1700000000000,"picks":[
        {"state":"asked","album":{"title":"Waiting","musicbrainz_id":"22222222-2222-4222-8222-222222222222"}},
        {"state":"no","album":{"title":"Passed"}},
        {"state":"arrived","plays":3,"album":{"title":"Found","artist_name":"R+B","musicbrainz_id":"11111111-1111-4111-8111-111111111111"}}]}],
        "next_cursor":"n+1","record":{"picked":14,"sampled":5,"answers":{"kept":2}}}
        """
    }

    func testWeeklyHistoryLanguageDoesNotChangeSearchOrAnswerCodes() async throws {
        let session = try await fixture(providers, challenge, token, pickHistory).link(name: "TV") { _ in }
        let filter = PastFilter(query: "  R+B  ", answer: .kept)
        let page = try await session.weekly(.past, filter: filter, language: .ja)
        XCTAssertEqual(filter.label(.ja), "保存済み · R+B")
        XCTAssertEqual(page.note, "全期間 · おすすめ14件 · 試聴5件 · 保存2件")
        XCTAssertEqual(page.albums.last?.status(.ja), "追加済み · 3回再生")
        XCTAssertTrue(calls[3].url!.absoluteString.contains("q=R%2BB"))
        XCTAssertTrue(calls[3].url!.absoluteString.contains("state=kept"))
        for language in AppLanguage.allCases {
            XCTAssertEqual(Set(PastAnswer.allCases.map { language[$0.title] }).count, 6)
            XCTAssertEqual(Set(PickAction.allCases.map { language[$0.title] }).count, 5)
        }
    }

    func testKeptPicksFilterAndPageWithoutChangingAnswers() async throws {
        let session = try await fixture(providers, challenge, token, pickHistory, pickHistory, pickHistory).link(name: "TV") { _ in }
        let home = try await session.homePicks([.kept])
        let preview = try XCTUnwrap(home.previews[.kept])
        XCTAssertEqual(preview.cards.map(\.title), ["Waiting", "Found"])
        XCTAssertTrue(calls[3].url!.absoluteString.contains("state=kept"))
        let filter = PastFilter(query: "  R+B  ", answer: .kept)
        let page = try await session.weekly(.past, filter: filter)
        XCTAssertEqual(page.note, "All weeks · 14 picks · 5 sampled · 2 kept")
        XCTAssertEqual(page.albums.map(\.playable), [false, true])
        XCTAssertTrue(try XCTUnwrap(page.albums.last).actions(.kept).isEmpty)
        XCTAssertEqual(page.albums.last?.status, "Arrived · 3 plays")
        XCTAssertEqual(page.selected(try XCTUnwrap(preview.cards.last?.weekly)).albums.first?.title, "Found")
        let more = try await session.weekly(.past, cursor: page.next, filter: filter)
        XCTAssertNil(page.appending(more).next)
        XCTAssertTrue(calls[5].url!.absoluteString.contains("q=R%2BB"))
        XCTAssertTrue(calls[5].url!.absoluteString.contains("cursor=n%2B1"))
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" && $0.url!.path.hasSuffix("/discover/weeks") })
        XCTAssertFalse(PastFilter(query: String(repeating: "X", count: 129)).valid)
        XCTAssertFalse(PastFilter(query: "a\nb").valid)
    }

    func testGenreFromPlayingSongKeepsLibraryActionsAndPagesOnlyOnRequest() async throws {
        let first = """
        {"genre":"Jazz","library":{"albums":[{"title":"Owned","local_id":"local","in_library":true}]},
         "popular":{"albums":[{"title":"Sample","artist_name":"Singer","in_library":false,"local_id":"wrong"}],
         "artists":[{"name":"Band","musicbrainz_id":"11111111-1111-4111-8111-111111111111"}],"has_more_artists":true}}
        """
        let second = """
        {"genre":"Jazz","library":{"albums":[{"title":"Owned","local_id":"local","in_library":true}]},
         "popular":{"artists":[{"name":"Next","local_id":"next","in_library":true}]}}
        """
        let songs = #"{"items":[{"id":"playable","title":"Song","artist_name":"Band","album_id":"local","album_title":"Owned"}]}"#
        let session = try await fixture(providers, challenge, token, first, second, songs).link(name: "TV") { _ in }
        func open(_ route: QuickMusic?, interactive: Bool = true) async throws -> [QuickRow] {
            try await XCTUnwrap(route).load(session, layout: shortcutsLayout, includeSamples: interactive)
        }
        var song = Track(id: "id", title: "Playing", artistName: "Artist", albumId: "", albumTitle: "")
        song.seed = RadioSeed(["genre": "Jazz"])
        let rows = try await open(QuickMusic.fromSong(song).folder)
        let menu = rows.first { $0.title == "Genre" }?.explore
        let options = try await open(menu)
        XCTAssertEqual(options.map(\.title), ["Songs", "Genre radio", "Discover genre"])
        XCTAssertEqual(options.first?.homePin?.key, "Jazz")
        XCTAssertEqual(options[1].homePin?.key, "genre:Jazz")
        let basic = try await open(menu, interactive: false)
        XCTAssertEqual(basic.count, 2)
        let route = options.last?.folder
        let unavailable = try await open(route, interactive: false)
        XCTAssertTrue(unavailable.isEmpty)
        XCTAssertEqual(calls.count, 3)
        let groups = try await open(route)
        XCTAssertEqual(groups.map(\.title), ["In your library", "Popular albums", "Popular artists", "More"])
        let samples = try await open(groups[1].folder)
        XCTAssertEqual(samples.first?.sample?.title, "Sample")
        XCTAssertNil(samples.first?.selection)
        let artists = try await open(groups[2].folder)
        let artist = try await open(artists.first?.folder)
        XCTAssertTrue(artist.contains { $0.title == "Artist radio" })
        XCTAssertEqual(calls.count, 4)
        let more = try await open(groups.last?.folder)
        XCTAssertEqual(more.map(\.title), ["Popular artists"])
        let next = try await open(more.first?.folder)
        XCTAssertEqual(next.first?.homePin?.key, "next")
        XCTAssertTrue(calls.last?.url?.query?.contains("artist_offset=24") == true)
        let albums = try await open(groups.first?.folder)
        let tracks = try await open(albums.first?.folder)
        XCTAssertEqual(tracks.first?.selection?.song.id, "playable")
        XCTAssertTrue(calls.last?.url?.query?.contains("album_id=local") == true)
    }

    func testLibraryGenresUseListenerCountsAndOpenFromThePlayer() async throws {
        let data = #"{"items":[{"name":"Soul","track_count":1},{"name":"R&B","track_count":8}]}"#
        let session = try await fixture(providers, challenge, token, data, data).link(name: "TV") { _ in }
        let shelf = HomeShelf.libraryGenres
        let layout = HomeLayout(shelves: [shelf])
        let link = try await session.homeBoard(layout.shelves, headings: [shelf])
        XCTAssertEqual(link.visible, layout.shelves)
        XCTAssertEqual(calls.count, 3)
        XCTAssertEqual(shelf.librarySource()?.destination, .genres)
        let board = try await session.homeBoard(layout.shelves)
        XCTAssertEqual(board.picks.map(\.pin.title), ["Soul", "R&B"])
        XCTAssertTrue(board.picks.allSatisfy { $0.shelf == shelf.title && $0.pin.kind == .genre })
        let root = try XCTUnwrap(QuickMusic.shortcuts(layout).first?.folder)
        let rows = try await root.load(session, layout: layout)
        XCTAssertEqual(rows.map(\.detail), ["1 track", "8 tracks"])
        XCTAssertTrue(rows.allSatisfy { $0.folder != nil })
        let menu = try await XCTUnwrap(rows.first?.explore).load(session, layout: layout, includeSamples: true)
        XCTAssertEqual(menu.last?.title, "Discover genre")
        XCTAssertEqual(calls.count, 5)
        XCTAssertTrue(calls.suffix(2).allSatisfy { $0.url?.path.hasSuffix("/api/v3/library/genres") == true })
    }

    func testHomeLinksSurviveEmptyFailedAndPendingPreviewsWithoutInventingContent() async throws {
        let sections: [HomeShelf] = [.genres, .top, .played, .byEar]
        let links = sections.filter { $0 != .top }
        let api = try await fixture(providers, challenge, token, #"{"sections":[]}"#, #"{"pages":{"home":[]}}"#, "invalid",
                                    #"{"sections":[],"refreshing":true}"#).link(name: "TV") { _ in }
        XCTAssertEqual(HomePicks().sections(sections), links)
        let empty = try await api.homeBoard(sections)
        XCTAssertEqual(empty.sections(sections), links)
        XCTAssertTrue(empty.emptyPreview(.genres))
        XCTAssertTrue(empty.emptyPreview(.played))
        XCTAssertFalse(empty.emptyPreview(.byEar))
        let failed = try await api.homeBoard(sections)
        XCTAssertEqual(failed.sections(sections), links)
        XCTAssertTrue(failed.unavailable.contains(.genres))
        XCTAssertFalse(failed.emptyPreview(.genres))
        let pending = try await api.homeBoard(sections)
        XCTAssertEqual(pending.sections(sections), links)
        XCTAssertFalse(pending.emptyPreview(.genres))
        XCTAssertFalse(pending.emptyPreview(.played))
        XCTAssertEqual(calls.count, 7)
    }

    func testHistoryHeadingsKeepRepeatedPlaysAndResolveAlbumsOnlyOnDemand() async throws {
        let doc = #"{"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{"type":"tracks","source":"local","items":[{"kind":"track","title":"Rivers","artist_name":"Unit","album_name":"Signals","local_album_id":"record01"},{"kind":"track","title":"Rivers","artist_name":"Unit","album_name":"Signals","local_album_id":"record01"},{"kind":"track","title":"You and I","album_name":"Night","release_group_mbid":"514914c2-19cb-4909-930b-c271b6d672af"}]}}}]}"#
        let api = try await fixture(providers, challenge, token, doc, doc, doc).link(name: "TV") { _ in }
        let shelves: [HomeShelf] = [.listens, .played, .week]
        let board = try await api.homeBoard(shelves, headings: Set(shelves))
        XCTAssertEqual(board.visible, shelves)
        XCTAssertEqual(calls.count, 3)
        let layout = HomeLayout(shelves: shelves)
        for shelf in [HomeShelf.listens, .played] {
            XCTAssertNil(shelf.headingSource(.albums, preview: true))
            let source = try XCTUnwrap(shelf.headingSource(.albums, preview: false))
            XCTAssertTrue(source.returnHome && source.usesPlayHistory && !source.isHome)
            let page = try await source.load(api, layout: layout)
            let data = try XCTUnwrap(page.recentPlays)
            if shelf == .listens {
                XCTAssertEqual(data.listens.map(\.title), ["Rivers", "Rivers", "You and I"])
                XCTAssertTrue(data.albumNeighbors.isEmpty)
            } else {
                XCTAssertEqual(data.listens.map(\.title), ["Signals", "Night"])
                XCTAssertEqual(data.albumNeighbors.map(\.key), ["record01"])
            }
        }
        let mixed = try await api.homeBoard(shelves, headings: [.listens, .week])
        XCTAssertNil(mixed.history)
        XCTAssertEqual(mixed.albumHistory?.count, 2)
        XCTAssertEqual(mixed.visible, shelves)
        XCTAssertEqual(calls.count, 6)
        XCTAssertTrue(calls.suffix(3).allSatisfy { $0.url?.path.hasSuffix("/api/v3/home") == true })
    }

    func testSongHeadingsOpenTheRightLibraryQueryOnlyOnDemand() async throws {
        let first = #"{"items":[{"id":"first","title":"One","artist_name":"Band","album_id":"a","album_title":"Record"}],"next":"more"}"#
        let second = #"{"items":[{"id":"second","title":"Two","artist_name":"Band","album_id":"a","album_title":"Record"}]}"#
        let session = try await fixture(providers, challenge, token, first, second, first, second, first, second)
            .link(name: "TV") { _ in }
        let shelves = [HomeShelf.tracks, .favorites, .rated]
        let layout = HomeLayout(shelves: shelves)
        let board = try await session.homeBoard(shelves, headings: Set(shelves))
        XCTAssertEqual(board.visible, shelves)
        XCTAssertTrue(board.picks.isEmpty && board.unavailable.isEmpty)
        XCTAssertEqual(calls.count, 3)
        var style = ShelfDisplay(suggested: HomeShelf.tracks.rawValue)
        style.preview = false
        let roots = QuickMusic.shortcuts(layout, displays: Dictionary(uniqueKeysWithValues: shelves.map { ($0.rawValue, style) }))
        for (i, shelf) in shelves.enumerated() {
            XCTAssertNil(shelf.librarySource(preview: true))
            XCTAssertTrue(try XCTUnwrap(shelf.librarySource()).returnHome)
            let rows = try await XCTUnwrap(roots[i].folder).load(session, layout: layout)
            XCTAssertEqual(rows.first?.selection?.song.id, "first")
            let more = try await XCTUnwrap(rows.last?.folder).load(session, layout: layout)
            XCTAssertTrue(more.contains { $0.selection?.song.id == "second" })
            XCTAssertTrue(calls.last?.url?.query?.contains("after=more") == true)
            for call in calls.suffix(2) {
                let url = try XCTUnwrap(call.url)
                XCTAssertTrue(url.path.hasSuffix("/api/v3/library/tracks"))
                let query = url.query ?? ""
                XCTAssertEqual(query.contains("favorites=true"), shelf == .favorites)
                if shelf == .tracks { XCTAssertTrue(query.contains("sort=title")) }
                if shelf == .rated {
                    XCTAssertTrue(query.contains("rating=4") && query.contains("rating_mode=at_least"))
                    XCTAssertTrue(query.contains("sort=date_added") && query.contains("order=desc"))
                }
            }
        }
    }

    func testHeadingOnlyHomeListsUseLibraryPagingWithoutPrefetchingPreviews() async throws {
        let first = #"{"items":[{"id":"album","title":"Record","artist_name":"Band"}],"next":"more"}"#
        let session = try await fixture(providers, challenge, token, first, #"{"items":[]}"#, #"{"items":[]}"#)
            .link(name: "TV") { _ in }
        let shelves = [HomeShelf.added, .libraryAlbums, .libraryArtists, .playlists, .genres]
        let layout = HomeLayout(shelves: shelves)
        let board = try await session.homeBoard(shelves, headings: Set(shelves))
        XCTAssertEqual(board.visible, shelves)
        XCTAssertEqual(calls.count, 3)
        XCTAssertEqual(shelves.compactMap(\.libraryDestination), [.added, .albums, .artists, .playlists, .genres])
        XCTAssertNil(HomeShelf.played.librarySource())
        var style = ShelfDisplay(suggested: HomeShelf.added.rawValue)
        style.preview = false
        let roots = QuickMusic.shortcuts(layout, displays: [HomeShelf.added.rawValue: style])
        let rows = try await XCTUnwrap(roots.first?.folder).load(session, layout: layout)
        XCTAssertEqual(rows.map(\.title), ["Record", "More"])
        XCTAssertTrue(calls.last?.url?.query?.contains("sort=date_added") == true)
        XCTAssertTrue(calls.last?.url?.query?.contains("order=desc") == true)
        _ = try await XCTUnwrap(rows.last?.folder).load(session, layout: layout)
        XCTAssertTrue(calls.last?.url?.query?.contains("after=more") == true)
        let artists = try XCTUnwrap(HomeShelf.libraryArtists.librarySource(.contributors))
        XCTAssertTrue(artists.returnHome)
        _ = try await artists.load(session, layout: layout)
        XCTAssertTrue(calls.last?.url?.query?.contains("scope=contributors") == true)
    }

    func testWeeklyRoutesAreLazyAndRespectShelfOrderAndOwnership() async throws {
        let week = """
            {"status":"ready","set":{"picks":[{"album":{"title":"Catalog","local_id":"stale","in_library":false}},
            {"album":{"title":"Mine","artist_name":"Band","local_id":"owned","in_library":true}}]}}
            """
        let session = try await fixture(providers, challenge, token, week, pickHistory, #"{"items":[]}"#)
            .link(name: "TV") { _ in }
        let home = HomeLayout(shelves: [.week, .past])
        let roots = QuickMusic.shortcuts(home)
        XCTAssertEqual(roots.prefix(2).map(\.title), ["This week", "Past weeks"])
        let order = DiscoverLayout(order: "weekly_set,later,preview_past,preview_week")
        let discover = try XCTUnwrap(roots.first { $0.title == "Discover" }?.folder)
        let board = try await discover.load(session, layout: home, discover: order)
        let options = try await XCTUnwrap(board.first?.folder).load(session, layout: home)
        XCTAssertEqual(options.map(\.title), ["Later", "Past weeks", "This week"])
        XCTAssertEqual(calls.count, 3)
        let items = try await XCTUnwrap(options.last?.folder).load(session, layout: home)
        XCTAssertEqual(items.map(\.title), ["Mine"])
        let previous = try await XCTUnwrap(roots[1].folder).load(session, layout: home)
        XCTAssertEqual(previous.last?.title, "More")
        let more = try await XCTUnwrap(previous.last?.folder).load(session, layout: home)
        XCTAssertTrue(more.isEmpty)
        XCTAssertEqual(calls.dropFirst(3).compactMap { $0.url?.lastPathComponent }, ["week", "weeks", "weeks"])
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" && $0.url?.query?.contains("state=") != true })
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("cursor=n%2B1") == true)
    }

    func testRemoteNextPickChecksTheCurrentWeekAndNeverSubstitutesAnAlbum() async throws {
        let group = "11111111-1111-4111-8111-111111111111"
        let album = #"{"title":"Outside","artist_name":"First + Last","musicbrainz_id":"\#(group)","in_library":false}"#
        let teaser = #"{"sections":[],"discover_preview":{"next":{"pick_no":1,"album":\#(album)}}}"#
        let week = #"{"status":"ready","set":{"picks":[{"state":"open","album":\#(album)}]}}"#
        let answered = week.replacingOccurrences(of: "open", with: "later")
        let changed = week.replacingOccurrences(of: group, with: "22222222-2222-4222-8222-222222222222")
        let session = try await fixture(providers, challenge, token, teaser, week, teaser, answered, teaser, changed,
                                        #"{"sections":[]}"#).link(name: "TV") { _ in }
        let home = HomeLayout(recent: false, shelves: [.nextPick])
        let choices = QuickMusic.shortcuts(home)
        let route = try XCTUnwrap(choices.first?.folder)
        XCTAssertEqual(route.title, "Next Discover pick")
        let car = try await QuickMusic.library.load(session, layout: home)
        XCTAssertFalse(car.contains { $0.title == "Home" })
        let discover = try XCTUnwrap(choices.first { $0.title == "Discover" }?.folder)
        let board = try await discover.load(session, layout: home, discover: DiscoverLayout(order: "discover_preview"))
        let options = try await XCTUnwrap(board.first?.folder).load(session, layout: home, includeSamples: true)
        XCTAssertEqual(calls.count, 3)
        let rows = try await XCTUnwrap(options.first?.folder).load(session, layout: home, includeSamples: true)
        let row = try XCTUnwrap(rows.first)
        XCTAssertEqual(row.weekly?.group, group)
        XCTAssertEqual(row.sample?.artist, "First + Last")
        XCTAssertNil(row.selection)
        XCTAssertNil(row.homePin)
        XCTAssertNil(row.explore)
        for _ in 0..<3 {
            let stale = try await route.load(session, layout: home, includeSamples: true)
            XCTAssertTrue(stale.isEmpty)
        }
        XCTAssertEqual(calls.dropFirst(3).compactMap { $0.url?.lastPathComponent },
                       ["home", "week", "home", "week", "home", "week", "home"])
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testWeeklyArtistsUseTheCreditedMBIDAndLeaveCarRowsAlone() async throws {
        let id = "abcd1111-1111-4111-8111-111111111111"
        let week = """
            {"status":"ready","set":{"picks":[
            {"album":{"title":"Outside","artist_name":"Band","artist_id":"\(id.uppercased())"}},
            {"album":{"title":"Mine","artist_name":"Band","artist_id":"\(id)","local_id":"lp","in_library":true}},
            {"album":{"title":"Other","artist_name":"Band","artist_id":"library-artist"}},
            {"album":{"title":"Blank","artist_name":" ","artist_id":"\(id)","local_id":"x","in_library":true}}]}}
            """
        let session = try await fixture(providers, challenge, token, week, #"{"songs":[{"title":"One"}]}"#, week)
            .link(name: "TV") { _ in }
        let home = HomeLayout(shelves: [.week])
        let route = try XCTUnwrap(QuickMusic.shortcuts(home).first?.folder)
        let rows = try await route.load(session, layout: home, includeSamples: true)
        XCTAssertEqual(rows.first?.exploreLabel, "Artist")
        XCTAssertNotNil(rows.first?.sample)
        XCTAssertNotNil(rows[1].folder)
        XCTAssertNil(rows[2].explore)
        XCTAssertNil(rows[3].explore)
        let artist = try await XCTUnwrap(rows[0].explore).load(session, layout: home, includeSamples: true)
        let owned = try await XCTUnwrap(rows[1].explore).load(session, layout: home)
        XCTAssertEqual(artist.first?.homePin?.key, "artist:" + id)
        XCTAssertEqual(artist.first?.homePin, owned.first?.homePin)
        XCTAssertEqual(calls.count, 4)
        let hits = try await XCTUnwrap(artist.first { $0.title == "Top songs" }?.folder)
            .load(session, layout: home, includeSamples: true)
        XCTAssertEqual(hits.first?.sample?.title, "One")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/artists/" + id + "/top-songs")
        let car = try await route.load(session, layout: home)
        XCTAssertTrue(car.allSatisfy { $0.explore == nil && $0.sample == nil })
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testRemoteWeeklySamplesStaySeparateFromLibraryAndCarPlayback() async throws {
        let week = """
            {"status":"ready","set":{"picks":[
            {"album":{"title":"Outside","artist_name":"Band","local_id":"stale","in_library":false}},
            {"album":{"title":"Incomplete"}},
            {"album":{"title":"Mine","artist_name":"Band","local_id":"local","in_library":true}}]}}
            """
        let session = try await fixture(providers, challenge, token, week, week).link(name: "TV") { _ in }
        let home = HomeLayout(shelves: [.week])
        let route = try XCTUnwrap(QuickMusic.shortcuts(home).first?.folder)
        let rows = try await route.load(session, layout: home, includeSamples: true)
        XCTAssertEqual(rows.map(\.title), ["Outside", "Mine"])
        XCTAssertEqual(rows.first?.sample?.kind, .album)
        XCTAssertNil(rows.first?.folder)
        XCTAssertNotNil(rows.last?.folder)
        XCTAssertNil(rows.last?.sample)
        XCTAssertTrue(route.completeTracks(rows).isEmpty)
        XCTAssertNil(route.pagedStart(rows))
        let car = try await route.load(session, layout: home)
        XCTAssertEqual(car.map(\.title), ["Mine"])
        XCTAssertEqual(calls.count, 5)
    }

    func testRemoteChartsOfferPreviewsOnlyWhenThereIsNoLibraryMatch() async throws {
        let chart = chartDoc.replacingOccurrences(of: #""title":"Other""#, with: #""title":"Other","artist_name":"Band""#)
        let session = try await fixture(providers, challenge, token, chart, #"{"items":[]}"#, matchDoc)
            .link(name: "TV") { _ in }
        let home = shortcutsLayout
        let discover = try XCTUnwrap(QuickMusic.shortcuts(home).first { $0.title == "Discover" }?.folder)
        let order = DiscoverLayout(order: "weekly_exploration,top_picks")
        let board = try await discover.load(session, layout: home, discover: order)
        let groups = try await XCTUnwrap(board.first?.folder).load(session, layout: home, includeSamples: true)
        let entries = try await XCTUnwrap(groups.last?.folder).load(session, layout: home, includeSamples: true)
        XCTAssertEqual(entries.map(\.title), ["One", "Other", "Two"])
        XCTAssertEqual(entries[1].sample?.kind, .album)
        let tracks = try await XCTUnwrap(groups.first?.folder).load(session, layout: home, includeSamples: true)
        let track = try XCTUnwrap(tracks.first?.folder)
        XCTAssertEqual(calls.count, 4)
        let missing = try await track.load(session, layout: home, includeSamples: true)
        XCTAssertEqual(missing.first?.sample?.kind, .track)
        XCTAssertNil(missing.first?.weekly)
        let found = try await track.load(session, layout: home, includeSamples: true)
        XCTAssertNil(found.first?.sample)
        XCTAssertEqual(found.first?.selection?.song.id, "track")
    }

    func testTVArrivalsResolveOnlySelectedLocalAlbums() async throws {
        let match = #"{"items":[{"album_id":"local"}]}"#
        let session = try await fixture(providers, challenge, token, pickHistory, match, #"{"items":[{"id":"a","title":"Song","artist_name":"Band","album_title":"Album","album_id":"local"}]}"#, pickHistory).link(name: "TV") { _ in }
        let home = HomeLayout(shelves: [.kept])
        let route = try XCTUnwrap(QuickMusic.shortcuts(home).first?.folder)
        let rows = try await route.load(session, layout: home)
        XCTAssertEqual(rows.map(\.title), ["Found", "More"])
        XCTAssertEqual(calls.count, 4)
        let tracks = try await XCTUnwrap(rows.first?.folder).load(session, layout: home)
        XCTAssertTrue(calls[4].url!.path.hasSuffix("/library/albums/match/11111111-1111-4111-8111-111111111111"))
        XCTAssertTrue(calls[5].url!.absoluteString.contains("album_id=local"))
        XCTAssertEqual(tracks.first?.selection?.song.id, "a")
        let more = try await XCTUnwrap(rows.last?.folder).load(session, layout: home)
        XCTAssertEqual(more.map(\.title), ["Found"])
        XCTAssertTrue(calls[6].url!.absoluteString.contains("cursor=n%2B1"))
    }

    func testWeeklyAlbumUsesOnlyTheOwnedLocalIDWithoutCatalogLookup() async throws {
        let week = """
        {"status":"ready","set":{"picks":[
            {"state":"open","album":{"title":"Signals","local_id":"record01","in_library":true}},
            {"state":"open","album":{"title":"Signals","local_id":"wrong","in_library":false}}
        ]}}
        """
        let session = try await fixture(providers, challenge, token, week).link(name: "TV") { _ in }
        let picks = try await session.weekly(.week).albums
        let pin = try await session.weeklyPin(XCTUnwrap(picks.first))
        XCTAssertEqual(pin.key, "record01")
        let other = try XCTUnwrap(picks.last)
        XCTAssertFalse(other.playable)
        do { _ = try await session.weeklyPin(other); XCTFail("Unexpected album") }
        catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 4)
    }

    func testStaleAndPendingPicksCannotStartUnrelatedMusic() async throws {
        let session = try await fixture(providers, challenge, token, pickHistory, #"{"items":[{"album_id":"wrong","release_group_mbid":"22222222-2222-4222-8222-222222222222"}]}"#).link(name: "TV") { _ in }
        let page = try await session.weekly(.kept)
        for entry in page.albums {
            do { _ = try await session.weeklyPin(entry); XCTFail("Unexpected album") }
            catch DNError.invalidResponse {}
        }
        XCTAssertEqual(calls.count, 5)
    }

    func testQueueArrivalRequiresCompleteAlbum() async throws {
        let match = #"{"items":[{"album_id":"local"}]}"#
        let song = #"{"items":[{"id":"a","title":"Song","artist_name":"Band","album_title":"Album","album_id":"local"}]}"#
        let first = String(song.dropLast()) + #","next":"two"}"#
        let second = song.replacingOccurrences(of: "\"a\"", with: "\"b\"")
        let wrong = song.replacingOccurrences(of: "local", with: "unrelated")
        let session = try await fixture(providers, challenge, token, pickHistory, match, first, second,
                                        match, first, first, match, first, wrong).link(name: "TV") { _ in }
        let history = try await session.weekly(.kept)
        let pick = try XCTUnwrap(history.albums.last)
        let tracks = try await session.weeklyTracks(pick)
        XCTAssertEqual(tracks.map(\.id), ["a", "b"])
        XCTAssertTrue(calls[6].url!.absoluteString.contains("after=two"))
        for _ in 0..<2 {
            do { _ = try await session.weeklyTracks(pick); XCTFail("Partial album") }
            catch DNError.invalidResponse {}
        }
        XCTAssertEqual(calls.count, 13)
    }

    private var chartDoc: String {
        """
        {"sections":[
        {"key":"top_picks","content":{"shape":"shelf","shelf":{"title":"Chart","items":[
            {"kind":"album","title":"One","in_library":true,"local_id":"album","artist_name":"A"},
            {"kind":"album","title":"Other","in_library":false,"local_id":"stale","musicbrainz_id":"11111111-1111-4111-8111-111111111111"},
            {"kind":"artist","name":"Wrong","in_library":false,"local_id":"stale"},
            {"kind":"artist","name":"Two","in_library":true,"local_id":"artist"}]}}},
        {"key":"genre_list","content":{"shape":"shelf","shelf":{"title":"Genres","items":[{"kind":"genre","name":"Soul"}]}}},
        {"key":"weekly_exploration","content":{"shape":"weekly","weekly":{"tracks":[
            {"title":"Song &","artist_name":"Band","recording_mbid":"514914c2-19cb-4909-930b-c271b6d672af"},
            {"title":"Unidentified"}]}}}]}
        """
    }

    func testCustomHeadingsFollowTheSelectedRouteAndItsNextPage() async throws {
        let next = #"{"offset":0,"limit":24,"has_more":true,"items":[{"title":"Outside","in_library":false}]}"#
        let session = try await fixture(providers, challenge, token, next, next).link(name: "TV") { _ in }
        var home = HomeLayout(shelves: [.popularMonth, .rated])
        home.rename(.popularMonth, "Family albums")
        home.rename(.rated, "Keepers")
        let roots = QuickMusic.shortcuts(home)
        var order = DiscoverLayout(order: "popular_month")
        order.rename(.popularMonth, "Classics")
        let discover = try XCTUnwrap(roots.first { $0.title == "Discover" }?.folder)
        let menu = try await discover.load(session, layout: home, discover: order)
        let board = try await XCTUnwrap(menu.first?.folder).load(session, layout: home, includeSamples: true)
        XCTAssertEqual(roots[1].folder?.title, "Keepers")
        for (entry, expected) in [(roots.first, "Family albums"), (board.first, "Classics")] {
            let folder = try XCTUnwrap(entry?.folder)
            XCTAssertEqual(entry?.title, expected)
            XCTAssertEqual(folder.title, expected)
            let rows = try await folder.load(session, layout: home)
            var history = QuickHistory()
            history.open(folder, rows: rows)
            XCTAssertEqual(history.current.title, expected)
            XCTAssertEqual(rows.first?.title, "More")
            XCTAssertEqual(rows.first?.folder?.title, expected)
        }
        XCTAssertEqual(calls.count, 5)
    }

    func testQuickChartsKeepIndependentRangesAndPageAfterCatalogOnlyResults() async throws {
        let skip = #"{"offset":0,"limit":24,"has_more":true,"items":[{"title":"Outside","in_library":false}]}"#
        let held = #"{"items":[{"title":"Inside","in_library":true,"local_id":"a"}]}"#
        let session = try await fixture(providers, challenge, token, skip, held, held).link(name: "TV") { _ in }
        let home = HomeLayout(shelves: [.popularMonth])
        var style = ShelfDisplay(suggested: "popular_month")
        style.period = .year
        let roots = QuickMusic.shortcuts(home, displays: ["popular_month": style])
        XCTAssertEqual(roots.first?.title, "Popular albums · This year")
        let more = try await XCTUnwrap(roots.first?.folder).load(session, layout: home)
        XCTAssertEqual(more.map(\.title), ["More"])
        let second = try await XCTUnwrap(more.first?.folder).load(session, layout: home)
        XCTAssertEqual(second.map(\.title), ["Inside"])
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("offset=24") == true)
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.url!.absoluteString.contains("range=this_year") })
        var order = DiscoverLayout(order: "popular_month")
        style.period = .all
        order.style(.popularMonth, style)
        let discover = try XCTUnwrap(roots.first { $0.title == "Discover" }?.folder)
        let menu = try await discover.load(session, layout: home, discover: order)
        let sections = try await XCTUnwrap(menu.first?.folder).load(session, layout: home)
        XCTAssertEqual(calls.count, 5)
        XCTAssertEqual(sections.map(\.title), ["Popular albums · All time"])
        let all = try await XCTUnwrap(sections.first?.folder).load(session, layout: home)
        XCTAssertEqual(all.map(\.title), ["Inside"])
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("range=all_time") == true)
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testCarHomeIsBoundedAndHasNoRecursiveLibraryOrExtraFallbacks() async throws {
        let session = try await fixture(providers, challenge, token).link(name: "Phone") { _ in }
        let home = HomeLayout(recent: false, shelves: [.requests])
        let saved = (1...48).map { index in
            var filter = FilteredSection()
            filter.name = "Set \(index)"
            filter.home = SectionSlot()
            return filter
        }
        let roots = QuickMusic.shortcuts(home, filters: saved)
        XCTAssertEqual(roots.count, 41)
        let more = try await XCTUnwrap(roots.last?.folder).load(session, layout: home)
        XCTAssertEqual(more.first?.title, "Set 41")
        let library = try await QuickMusic.library.load(session, layout: home, filters: saved)
        let first = try await XCTUnwrap(library.first { $0.title == "Home" }?.folder).load(session, layout: home)
        let last = try await XCTUnwrap(first.last?.folder).load(session, layout: home)
        XCTAssertEqual((first.dropLast() + last).map(\.title), saved.map(\.name))
        let empty = try await QuickMusic.library.load(session, layout: home)
        XCTAssertFalse(empty.contains { $0.title == "Home" })
        XCTAssertEqual(calls.count, 3)
    }

    func testWeeklyBatchUsesExactMatchesAndKeepsRepeatsAcrossRemotePages() async throws {
        let song = #"{"title":"Song &","artist_name":"Band","recording_mbid":"514914c2-19cb-4909-930b-c271b6d672af"}"#
        let other = song.replacingOccurrences(of: "Song &", with: "Second").replacingOccurrences(of: "514914c2", with: "614914c2")
        let chart = chartDoc.replacingOccurrences(of: #"{"title":"Unidentified"}"#, with: other + "," + song)
        let another = matchDoc.replacingOccurrences(of: "514914c2", with: "614914c2").replacingOccurrences(of: "\"track\"", with: "\"another\"")
        let session = try await fixture(providers, challenge, token, chart, matchDoc, another).link(name: "TV") { _ in }
        let discover = try XCTUnwrap(QuickMusic.shortcuts(shortcutsLayout).first { $0.title == "Discover" }?.folder)
        let menu = try await discover.load(session, layout: shortcutsLayout, discover: DiscoverLayout(order: "weekly_exploration"))
        let sections = try await XCTUnwrap(menu.first?.folder).load(session, layout: shortcutsLayout)
        let rows = try await XCTUnwrap(sections.first?.folder).load(session, layout: shortcutsLayout)
        XCTAssertEqual(rows.first?.title, "Find library songs")
        XCTAssertEqual(calls.count, 4)
        let folder = try XCTUnwrap(rows.first?.folder)
        let results = try await folder.load(session, layout: shortcutsLayout, limit: 2)
        XCTAssertEqual(folder.completeTracks(results).map(\.id), ["track", "another", "track"])
        XCTAssertEqual(calls.count, 6)
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testMyDiscoverRespectsLayoutAndResolvesOnlyTheSelectedMatch() async throws {
        let session = try await fixture(providers, challenge, token, chartDoc, matchDoc, matchDoc).link(name: "TV") { _ in }
        let home = shortcutsLayout
        let order = DiscoverLayout(order: "weekly_exploration,top_picks,from_your_shelves")
        let discover = try XCTUnwrap(QuickMusic.shortcuts(home).first { $0.title == "Discover" }?.folder)
        let menu = try await discover.load(session, layout: home, discover: order)
        XCTAssertEqual(calls.count, 3)
        let sections = try await XCTUnwrap(menu.first?.folder).load(session, layout: home)
        XCTAssertEqual(sections.map(\.title), ["Weekly exploration", "Top picks for you"])
        let weekly = try await XCTUnwrap(sections.first?.folder).load(session, layout: home)
        XCTAssertEqual(weekly.count, 1)
        let chart = try XCTUnwrap(sections.last?.folder)
        let entries = try await chart.load(session, layout: home)
        XCTAssertEqual(entries.map(\.title), ["One", "Two"])
        XCTAssertTrue(chart.completeTracks(entries).isEmpty)
        XCTAssertEqual(calls.count, 4)
        let album = try await XCTUnwrap(entries.first?.folder).load(session, layout: home)
        XCTAssertEqual(album.first?.selection?.song.id, "track")
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("album_id=album") == true)
        let match = try await XCTUnwrap(weekly.first?.folder).load(session, layout: home)
        XCTAssertEqual(match.first?.selection?.song.id, "track")
        XCTAssertEqual(calls.count, 6)
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testQuickFiltersKeepSlotsAcrossHiddenSectionsAndChartsUseLibraryMatches() async throws {
        let home = HomeLayout(recent: false, shelves: [.savedMixes, .topPicks, .popular])
        var filter = FilteredSection()
        filter.name = "My songs"
        filter.query = "Song &"
        filter.favoritesOnly = true
        filter.home = SectionSlot()
        filter.home?.after = 1
        var guests = FilteredSection()
        guests.name = "Guests"
        guests.kind = .artists
        guests.scope = .contributors
        guests.home = SectionSlot()
        guests.home?.after = 99
        var hidden = FilteredSection()
        hidden.name = "Library only"
        let roots = QuickMusic.shortcuts(home, filters: [filter, guests, hidden])
        XCTAssertEqual(roots.prefix(4).map(\.title), ["My songs", "Top picks for you", "Popular albums", "Guests"])
        XCTAssertFalse(roots.contains { ["Library only", "Recently added tracks"].contains($0.title) })
        let popular = chartDoc.replacingOccurrences(of: "top_picks", with: "popular_albums")
        let session = try await fixture(providers, challenge, token, matchDoc, chartDoc, popular, #"{"items":[]}"#).link(name: "TV") { _ in }
        let songs = try await XCTUnwrap(roots.first?.folder).load(session, layout: home)
        XCTAssertEqual(songs.first?.selection?.song.id, "track")
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("q=Song%20%26") == true)
        for root in roots.dropFirst().prefix(2) {
            let items = try await XCTUnwrap(root.folder).load(session, layout: home)
            XCTAssertEqual(items.map(\.title), ["One", "Two"])
        }
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/home") == true)
        _ = try await XCTUnwrap(roots.dropFirst(3).first?.folder).load(session, layout: home)
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("scope=contributors") == true)
    }

    private var eventsDoc: String { #"{"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{"source":"local","type":"tracks","items":[{"kind":"track","title":"Song &","artist_name":"Band","album_name":"First","musicbrainz_id":"514914c2-19cb-4909-930b-c271b6d672af"},{"kind":"track","title":"Unknown"},{"kind":"track","title":"Second","album_name":"Direct","local_album_id":"album"}]}}}]}"# }
    private var matchDoc: String { #"{"items":[{"id":"track","title":"Song &","artist_name":"Band","album_id":"album","album_title":"First","recording_mbid":"514914c2-19cb-4909-930b-c271b6d672af"}]}"# }
    private var ownDoc: String { #"{"sections":[{"key":"from_your_shelves","content":{"shape":"own_shelves","own_shelves":{"played_a_lot":[{"album":{"local_id":"a","title":"Frequent"}}],"never_played":[{"album":{"local_id":"b","title":"Unheard"}}]}}}]}"# }

    func testUntaggedRecentPlayRequiresOneExactLocalSongAcrossPages() async throws {
        let home = HomeLayout(shelves: [.listens])
        let doc = #"""
        {"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{"source":"local","type":"tracks","items":[
            {"kind":"track","title":"River 01","artist_name":"Studio Lab","album_name":"Night Drive"},
            {"kind":"track","title":"River 01","artist_name":"Studio Lab","album_name":"Night Drive","musicbrainz_id":"invalid"},
            {"kind":"track","title":"River 01","artist_name":"Studio Lab"}
        ]}}}]}
        """#
        let hit = #"{"id":"a","title":"River 01","artist_name":"Studio Lab","album_id":"album","album_title":"Night Drive"}"#
        let first = #"{"items":[\#(hit)],"next":"more"}"#
        let other = hit.replacingOccurrences(of: #""a""#, with: #""b""#)
        let artist = other.replacingOccurrences(of: "Studio Lab", with: "Other")
        let album = hit.replacingOccurrences(of: "Night Drive", with: "Remixes")
        let title = other.replacingOccurrences(of: "River 01", with: "River 02")
        let api = try await fixture(providers, challenge, token, #"{"sections":[]}"#, #"{"pages":{"home":[]}}"#, doc,
                                    first, #"{"items":[\#(other)]}"#, first, #"{"items":[\#(artist)]}"#,
                                    #"{"items":[\#(album),\#(title)]}"#).link(name: "TV") { _ in }
        let empty = try await api.librarySection(.played)
        XCTAssertEqual(empty.note, .historyNoRecent)
        XCTAssertEqual(empty.note?.text(.ja), "最近再生した曲はありません。")
        let rows = try await XCTUnwrap(QuickMusic.shortcuts(home).first?.folder).load(api, layout: home)
        XCTAssertEqual(rows.map(\.title), ["River 01"])
        XCTAssertEqual(calls.count, 6)
        let replay = try XCTUnwrap(rows.first?.folder)
        let ambiguous = try await replay.load(api, layout: home)
        XCTAssertTrue(ambiguous.isEmpty)
        let found = try await replay.load(api, layout: home)
        XCTAssertEqual(found.first?.selection?.song.id, "a")
        let unrelated = try await replay.load(api, layout: home)
        XCTAssertTrue(unrelated.isEmpty)
        XCTAssertEqual(calls.count, 11)
    }

    func testHistoryResolvesOnDemandAndNeverChoosesAnAmbiguousFile() async throws {
        let other = matchDoc.replacingOccurrences(of: "\"track\"", with: "\"other\"")
        let duplicate = String(matchDoc.dropLast(2)) + "," + String(other.drop { $0 != "[" }.dropFirst())
        let session = try await fixture(providers, challenge, token, eventsDoc, matchDoc, duplicate,
                                        eventsDoc, matchDoc, matchDoc).link(name: "TV") { _ in }
        let home = HomeLayout(shelves: [.listens, .played])
        let roots = QuickMusic.shortcuts(home)
        let tracks = try await XCTUnwrap(roots[0].folder).load(session, layout: home)
        XCTAssertEqual(tracks.map(\.title), ["Song &"])
        XCTAssertEqual(calls.count, 4)
        let song = try XCTUnwrap(tracks.first?.folder)
        let found = try await song.load(session, layout: home)
        XCTAssertEqual(found.first?.selection?.song.id, "track")
        let ambiguous = try await song.load(session, layout: home)
        XCTAssertTrue(ambiguous.isEmpty)
        let albums = try await XCTUnwrap(roots[1].folder).load(session, layout: home)
        XCTAssertEqual(albums.map(\.title), ["First", "Direct"])
        XCTAssertEqual(calls.count, 7)
        let album = try await XCTUnwrap(albums.first?.folder).load(session, layout: home)
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("album_id=album") == true)
        XCTAssertEqual(album.first?.selection?.song.id, "track")
        XCTAssertEqual(calls.count, 9)
    }

    func testCarAndTVDiscoverReachBothLocalShelves() async throws {
        let session = try await fixture(providers, challenge, token, ownDoc, ownDoc).link(name: "TV") { _ in }
        let car = try await QuickMusic.library.load(session, layout: shortcutsLayout)
        let discover = try XCTUnwrap(car.first { $0.title == "Discover" }?.folder)
        XCTAssertTrue(car.contains { $0.title == HomeShelf.listens.title })
        let rows = try await discover.load(session, layout: shortcutsLayout)
        XCTAssertEqual(calls.count, 3)
        let route = try XCTUnwrap(rows.first { $0.title == "Rediscover" }?.folder)
        let albums = try await route.load(session, layout: shortcutsLayout)
        XCTAssertEqual(albums.map(\.title), ["Frequent"])
        let home = HomeLayout(shelves: [.neverPlayed])
        let shortcut = try XCTUnwrap(QuickMusic.shortcuts(home).first?.folder)
        let unheard = try await shortcut.load(session, layout: home)
        XCTAssertEqual(unheard.map(\.title), ["Unheard"])
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testArtworkHistoryReturnsToTheSelectedOccurrenceAndSearchCategory() async throws {
        let response = #"{"items":[{"id":"s","title":"Song","artist_name":"A","album_title":"Two","album_id":"b"},{"id":"t","title":"Song","artist_name":"A","album_title":"Two","album_id":"b"}]}"#
        let session = try await fixture(providers, challenge, token, response).link(name: "TV") { _ in }
        let folder = QuickMusic.search("Song")
        let rows = try await folder.load(session, layout: shortcutsLayout)
        var history = QuickHistory()
        history.beginSearch()
        history.editQuery("Song")
        history.remember(.category(.tracks))
        history.open(folder, rows: rows)
        let id = history.current.id
        for action in [QuickTarget.play, .shuffle, .queueAll] {
            history.remember(action)
            XCTAssertEqual(history.current.destination(rows, station: false), action)
        }
        let row = try XCTUnwrap(rows.first)
        history.remember(.row(1, enqueue: true))
        XCTAssertEqual(history.current.destination([row, row], station: false), .row(1, enqueue: true))
        XCTAssertEqual(history.current.destination([row, row], station: true), .row(1))
        XCTAssertEqual(history.current.destination([row], station: false), .row(0, enqueue: true))
        history.open(folder, rows: [])
        XCTAssertEqual(history.current.destination([], station: false), .back)
        XCTAssertTrue(history.back())
        XCTAssertEqual(history.current.id, id)
        XCTAssertTrue(history.back())
        XCTAssertEqual(history.current.query, "Song")
        XCTAssertEqual(history.current.destination([], station: false), .category(.tracks))
        XCTAssertTrue(history.back())
        XCTAssertTrue(history.atRoot)
        XCTAssertEqual(history.current.destination(rows, station: false), .search)
        history.beginSearch()
        XCTAssertEqual(history.current.query, "Song")
        history = QuickHistory()
        history.beginSearch()
        XCTAssertEqual(history.current.query, "")
    }

    func testArtworkHistoryKeepsRootAndLimitsMemoryDuringDeepPaging() {
        var history = QuickHistory()
        let id = history.current.id
        for _ in 0..<25 { history.open(.search("Song"), rows: []) }
        for _ in 0..<19 { XCTAssertTrue(history.back()) }
        XCTAssertEqual(history.current.id, id)
        XCTAssertFalse(history.back())
    }

    func testPagedPlaybackAndShuffleKeepQueryButNeverReuseOrderedCursor() async throws {
        func page(_ next: String) -> String {
            #"{"items":[{"id":"s","title":"Song","artist_name":"A","album_title":"Two","album_id":"b"}],"next":"\#(next)"}"#
        }
        let session = try await fixture(providers, challenge, token, page("ordered"), page("random"),
                                        page("later"), page("more").replacingOccurrences(of: #""id":"s""#, with: #""id":"u""#)).link(name: "TV") { _ in }
        let search = QuickMusic.search("Hot + Cold", in: .favorites)
        let rows = try await search.load(session, layout: shortcutsLayout)
        let first = try XCTUnwrap(search.pagedStart(rows))
        XCTAssertEqual(first.next?.cursor, "ordered")
        XCTAssertTrue(search.completeTracks(rows).isEmpty)
        let shuffled = try await first.shuffledStart(session)
        let next = try XCTUnwrap(shuffled.next)
        XCTAssertTrue(next.shuffle)
        XCTAssertEqual(next.cursor, "random")
        XCTAssertFalse(calls[4].url!.absoluteString.contains("after="))
        _ = try await next.load(session)
        for call in calls.dropFirst(4) {
            let address = call.url!.absoluteString
            XCTAssertTrue(address.contains("q=Hot%20%2B%20Cold"))
            XCTAssertTrue(address.contains("favorites=true"))
            XCTAssertTrue(address.contains("sort=random"))
        }
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("after=random"))
        let later = try XCTUnwrap(rows.last?.folder)
        let more = try await later.load(session, layout: shortcutsLayout)
        XCTAssertNil(later.pagedStart(more))
        XCTAssertEqual(more.first?.selection?.tracks.map(\.id), ["s", "u"])
        XCTAssertEqual(more.first?.selection?.index, 1)
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("after=ordered"))
    }

    func testQuickOrderAndCarBudget() {
        let rows = QuickMusic.shortcuts(shortcutsLayout)
        XCTAssertEqual(rows.prefix(3).map(\.title), ["Pinned to Home", HomeShelf.rated.title, HomeShelf.mixes.title])
        XCTAssertEqual(Set(rows.map(\.title)).count, rows.count)
        XCTAssertEqual(QuickMusic.carRoots(limit: 0, downloads: true).count, 4)
        XCTAssertEqual(QuickMusic.carRoots(limit: 4, downloads: true).last?.title, "Downloads")
        XCTAssertFalse(QuickMusic.carRoots(limit: 8, downloads: false).contains { $0.title == "Downloads" })
    }

    func testTVHomeOrderAndBatchActionsStayWithinTheSelectedList() async throws {
        let album = #"{"sections":[{"key":"library_albums","content":{"shape":"shelf","shelf":{"items":[{"kind":"album","local_id":"b","title":"Two"}]}}}]}"#
        let tracks = #"{"items":[{"id":"s","title":"Song","artist_name":"A","album_title":"Two","album_id":"b"},{"id":"t","title":"Song 2","artist_name":"A","album_title":"Two","album_id":"b"}]}"#
        let paged = String(tracks.dropLast()) + #","next":"n"}"#
        let session = try await fixture(providers, challenge, token, album, tracks, paged, tracks).link(name: "TV") { _ in }
        let shelves: [HomeShelf] = [.latest, .libraryAlbums, .genres, .anniversaries, .libraryArtists, .added]
        let home = HomeLayout(pins: [], shelves: shelves)
        let roots = QuickMusic.shortcuts(home)
        XCTAssertEqual(roots.prefix(shelves.count).map(\.title), shelves.map(\.title))
        let albums = try await XCTUnwrap(roots[1].folder).load(session, layout: home)
        let folder = try XCTUnwrap(albums.first?.folder)
        let rows = try await folder.load(session, layout: home)
        XCTAssertEqual(folder.completeTracks(rows).map(\.id), ["s", "t"])
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("album_id=b") == true)
        let search = QuickMusic.search("Song")
        let first = try await search.load(session, layout: home)
        XCTAssertTrue(search.completeTracks(first).isEmpty)
        let later = try XCTUnwrap(first.last?.folder)
        let second = try await later.load(session, layout: home)
        XCTAssertTrue(later.completeTracks(second).isEmpty)
    }

    func testQuickPinKeepsOccurrencesAcrossHostPages() async throws {
        let playlist = """
        {"id":"list","tracks":[
            {"source_type":"local","track_source_id":"a"},{"source_type":"local","track_source_id":"b"},
            {"source_type":"local","track_source_id":"a"}]}
        """
        let session = try await fixture(providers, challenge, token, playlist).link(name: "TV") { _ in }
        let pins = try await QuickMusic.pins.load(session, layout: shortcutsLayout)
        let page = try await XCTUnwrap(pins.first?.folder).load(session, layout: shortcutsLayout, limit: 2)
        let more = try await XCTUnwrap(page.last?.folder).load(session, layout: shortcutsLayout, limit: 2)
        XCTAssertEqual(try XCTUnwrap(pins.first?.folder).completeTracks(page).map(\.id), ["a", "b", "a"])
        XCTAssertTrue(try XCTUnwrap(page.last?.folder).completeTracks(more).isEmpty)
        let last = try XCTUnwrap(more.last?.selection)
        XCTAssertEqual(last.tracks.map(\.id), ["a", "b", "a"])
        XCTAssertEqual(last.index, 2)
        XCTAssertEqual(calls.count, 4)
    }

    func testQuickOfflineSearchUsesSavedMetadataAndChecksMembership() async throws {
        let session = try await fixture(providers, challenge, token).link(name: "Phone") { _ in }
        session.policy.offlineOnly = true
        let songs = [Track(id: "a", title: "Song", artistName: "Band", albumId: "x", albumTitle: "Café"),
                     Track(id: "b", title: "Song", artistName: "Band", albumId: "y", albumTitle: "Other")]
        let saved = DownloadedLibrary(songs, index: nil, feedback: FeedbackLedger())
        let rows = try await QuickMusic.search("cafe BAND").load(session, layout: shortcutsLayout, downloads: saved)
        let choice = try XCTUnwrap(rows.first?.selection)
        XCTAssertEqual(choice.tracks, [songs[0]])
        XCTAssertFalse(choice.available(ids: ["b"]))
        XCTAssertTrue(choice.available(ids: ["a"]))
        XCTAssertEqual(calls.count, 3)
    }

    func testQuickDownloadedAlbumChecksMembershipWithoutFetching() async throws {
        let session = try await fixture(providers, challenge, token).link(name: "TV") { _ in }
        let song = Track(id: "a", title: "Song", artistName: "Artist", albumId: "same", albumTitle: "Album")
        let saved = DownloadedLibrary([song], index: nil, feedback: FeedbackLedger())
        let albums = try await QuickMusic.files(.albums).load(session, layout: shortcutsLayout, downloads: saved)
        let rows = try await XCTUnwrap(albums.first?.folder).load(session, layout: shortcutsLayout, downloads: saved)
        let choice = try XCTUnwrap(rows.first?.selection)
        XCTAssertFalse(choice.available(ids: []))
        XCTAssertTrue(choice.available(ids: ["a"]))
        XCTAssertEqual(calls.count, 3)
    }

    func testRemoteMixPreviewsKeepLibraryOccurrencesAndSkipCarPlayback() async throws {
        let discover = """
        {"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[
            {"id":"m","name":"Today","tracks":[{"title":"New","artist_name":"Guest"},
            {"local_track_id":"s","title":"Song"},{"title":"Another","artist_name":"Guest"},
            {"local_track_id":"s","title":"Reprise"}]},
            {"id":"n","name":"All new","tracks":[{"title":"Outside","artist_name":"Guest"}]}
            ]}}]}
        """
        let session = try await fixture(providers, challenge, token, discover, discover, discover, discover).link(name: "TV") { _ in }
        let shelf = try XCTUnwrap(QuickMusic.shortcuts(shortcutsLayout).first { $0.title == HomeShelf.mixes.title }?.folder)
        let lists = try await shelf.load(session, layout: shortcutsLayout, includeSamples: true)
        XCTAssertEqual(lists.map(\.title), ["Today", "All new"])
        let folder = try XCTUnwrap(lists.first?.folder)
        let mix = try await folder.load(session, layout: shortcutsLayout, includeSamples: true)
        XCTAssertEqual(mix.map(\.title), ["New", "Song", "Another", "Reprise"])
        XCTAssertEqual(mix.compactMap { $0.sample?.artist }, ["Guest", "Guest"])
        XCTAssertEqual(mix.compactMap { $0.selection?.index }, [0, 1])
        XCTAssertNil(mix.first?.homePin)
        XCTAssertNil(mix.first?.explore)
        XCTAssertEqual(folder.completeTracks(mix).map(\.title), ["Song", "Reprise"])
        let firstWindow = try await folder.load(session, layout: shortcutsLayout, limit: 2, includeSamples: true)
        XCTAssertEqual(folder.completeTracks(firstWindow).count, 2)
        let onlySamples = try XCTUnwrap(lists.last?.folder)
        let rows = try await onlySamples.load(session, layout: shortcutsLayout, includeSamples: true)
        XCTAssertEqual(rows.first?.sample?.title, "Outside")
        XCTAssertTrue(onlySamples.completeTracks(rows).isEmpty)
        let mixedPin = HomeLayout(pins: [try XCTUnwrap(lists.first?.homePin)])
        let mixedLinks = try await QuickMusic.pins.load(session, layout: mixedPin, includeSamples: true)
        let linked = try XCTUnwrap(mixedLinks.first?.folder)
        let window = try await linked.load(session, layout: mixedPin, limit: 2, includeSamples: true)
        XCTAssertEqual(linked.completeTracks(window).map(\.title), ["Song", "Reprise"])
        XCTAssertTrue(try XCTUnwrap(window.last?.folder).completeTracks(mix).isEmpty)
        let pinned = HomeLayout(pins: [try XCTUnwrap(lists.last?.homePin)])
        let pins = try await QuickMusic.pins.load(session, layout: pinned, includeSamples: true)
        let opened = try await XCTUnwrap(pins.first?.folder).load(session, layout: pinned, includeSamples: true)
        XCTAssertEqual(opened.first?.sample?.title, "Outside")
        let cars = try await shelf.load(session, layout: shortcutsLayout)
        XCTAssertEqual(cars.map(\.title), ["Today"])
        let saved = try await XCTUnwrap(cars.first?.folder).load(session, layout: shortcutsLayout)
        XCTAssertEqual(saved.compactMap { $0.selection?.index }, [0, 1])
        XCTAssertEqual(saved.count, 2)
    }

    func testQuickStationSeedAndDailyMix() async throws {
        let discover = """
        {"sections":[
            {"key":"radio_sections","content":{"shape":"shelves","shelves":[{"title":"Radio: Rock","radio_seed_type":"genre","radio_seed_id":"Rock","items":[]}]}},
            {"key":"daily_mixes","content":{"shape":"mixes","mixes":[{"id":"m","name":"Today","tracks":[{"local_track_id":"s","title":"Song"}]}]}}]}
        """
        let radio = #"{"tracks":[{"in_library":true,"local_file_id":"a"},{"in_library":false,"local_file_id":"b"},{"in_library":true,"local_file_id":"c"}]}"#
        let session = try await fixture(providers, challenge, token, discover, discover, radio).link(name: "TV") { _ in }
        let roots = QuickMusic.shortcuts(shortcutsLayout)
        let mixes = try XCTUnwrap(roots.first { $0.title == HomeShelf.mixes.title }?.folder)
        let stations = try XCTUnwrap(roots.first { $0.title == HomeShelf.stations.title }?.folder)
        let lists = try await mixes.load(session, layout: shortcutsLayout)
        let mix = try await XCTUnwrap(lists.first?.folder).load(session, layout: shortcutsLayout)
        XCTAssertEqual(mix.first?.selection?.song.id, "s")
        XCTAssertNil(mix.first?.selection?.station)
        let channels = try await stations.load(session, layout: shortcutsLayout)
        let songs = try await XCTUnwrap(channels.first?.folder).load(session, layout: shortcutsLayout)
        XCTAssertTrue(try XCTUnwrap(channels.first?.folder).completeTracks(songs).isEmpty)
        let chosen = try XCTUnwrap(songs.last?.selection)
        XCTAssertEqual(chosen.song.id, "c")
        XCTAssertEqual(chosen.index, 1)
        XCTAssertEqual(chosen.station?.label, "Library radio · Rock")
        XCTAssertEqual(calls.count, 6)
    }

    func testTVSearchAllKeepsLibraryBucketsAndQueuesOnlySongs() async throws {
        let session = try await fixture(providers, challenge, token,
            #"{"artists":[{"kind":"artist","id":"a","title":"Rivers","in_library":true}],"albums":[{"kind":"album","id":"b","title":"River","in_library":true}],"tracks":[{"kind":"track","id":"1","title":"River road","in_library":true,"track":{"album_id":"b"}},{"kind":"track","id":"2","title":"External","in_library":false,"track":{"album_id":"c"}}]}"#).link(name: "TV") { _ in }
        let route = try XCTUnwrap(QuickMusic.searchAll(" River "))
        let rows = try await route.load(session, layout: shortcutsLayout)
        let params = URLComponents(url: calls[3].url!, resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertEqual(params?.first { $0.name == "scope" }?.value, "library")
        XCTAssertEqual(params?.first { $0.name == "q" }?.value, "River")
        XCTAssertEqual(rows.map(\.title), ["Rivers", "River", "River road"])
        XCTAssertTrue(rows.prefix(2).allSatisfy { $0.folder != nil && $0.folder?.searchHint == nil })
        XCTAssertEqual(rows.last?.selection?.tracks.map(\.id), ["1"])
        XCTAssertEqual(route.searchHint?.destination, .all)
        XCTAssertNil(QuickMusic.searchAll("   "))
        XCTAssertNil(QuickMusic.searchAll("X")?.searchHint)
    }

    func testTVRecentSearchRetainsContributorScopeAndRestoresFocusByKey() async throws {
        let session = try await fixture(providers, challenge, token,
            #"{"items":[{"id":"artist","name":"Rivers"}]}"#).link(name: "TV") { _ in }
        let hint = try XCTUnwrap(SearchHint("Rivers", .artists, scope: .contributors))
        let route = try XCTUnwrap(QuickMusic.repeatSearch(hint))
        var history = QuickHistory()
        history.beginSearch()
        history.editQuery("riv")
        history.remember(.recent(hint.id))
        let rows = try await route.load(session, layout: shortcutsLayout)
        let params = URLComponents(url: calls[3].url!, resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertEqual(params?.first { $0.name == "scope" }?.value, "contributors")
        XCTAssertEqual(route.searchHint?.id, hint.id)
        var searches = RecentSearches()
        searches.add(hint)
        searches.add(try XCTUnwrap(SearchHint(String(repeating: "riv", count: 50), .all)))
        searches.add(try XCTUnwrap(SearchHint("River", .tracks)))
        searches.add(try XCTUnwrap(SearchHint("Other", .all)))
        history.open(route, rows: rows)
        XCTAssertTrue(history.back())
        let recent = history.current.recent(searches)
        XCTAssertEqual(recent.map(\.term), ["River", "Rivers"])
        XCTAssertEqual(history.current.destination([], station: false, recent: recent), .recent(hint.id))
        XCTAssertEqual(history.current.destination([], station: false), .query)
        XCTAssertEqual(history.current.query, "riv")
    }

    func testQuickRemoteSearchSanitizesBeforeOpeningResults() {
        XCTAssertNil(QuickMusic.searchTerm("   "))
        XCTAssertNil(QuickMusic.searchTerm("a\nb"))
        XCTAssertNil(QuickMusic.searchTerm(String(repeating: "🌻", count: 65)))
        XCTAssertEqual(QuickMusic.searchTerm("  A + B "), "A + B")
    }

    func testRemoteSearchKeepsTermOnListButOpensWholeAlbum() async throws {
        let session = try await fixture(providers, challenge, token,
            #"{"items":[{"id":"a","title":"Mix","artist_name":"Band"}],"next":"n+1"}"#,
            #"{"items":[{"id":"b","title":"Mix 2","artist_name":"Band"}]}"#,
            #"{"items":[{"id":"song","title":"Entire album","artist_name":"Band","album_title":"Mix 2","album_id":"b"}]}"#,
            #"{"items":[{"id":"artist","name":"Mix Band"}]}"#,
            #"{"items":[{"name":"Remix"},{"name":"Ambient"}]}"#,
            #"{"playlists":[{"name":"My Mix","id":"p"},{"name":"Hidden Mix","id":"x","is_redacted":true}]}"#,
            #"{"items":[]}"#).link(name: "TV") { _ in }
        func search(_ block: LibraryBlock) async throws -> [QuickRow] {
            try await QuickMusic.search(" mix ", in: block).load(session, layout: shortcutsLayout)
        }
        let first = try await search(.albums)
        let more = try await XCTUnwrap(first.last?.folder).load(session, layout: shortcutsLayout)
        let tracks = try await XCTUnwrap(more.first?.folder).load(session, layout: shortcutsLayout)
        XCTAssertEqual(tracks.first?.selection?.song.title, "Entire album")
        func parameter(_ i: Int, _ name: String) -> String? {
            URLComponents(url: calls[i + 3].url!, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == name }?.value
        }
        XCTAssertEqual(parameter(1, "after"), "n+1")
        XCTAssertEqual(parameter(1, "q"), "mix")
        XCTAssertEqual(parameter(2, "album_id"), "b")
        XCTAssertNil(parameter(2, "q"))
        let artists = try await search(.artists)
        XCTAssertEqual(artists.first?.title, "Mix Band")
        XCTAssertEqual(parameter(3, "scope"), "all")
        let genres = try await search(.genres)
        XCTAssertEqual(genres.map(\.title), ["Remix"])
        let lists = try await search(.playlists)
        XCTAssertEqual(lists.map(\.title), ["My Mix"])
        let favorites = try await search(.favorites)
        XCTAssertTrue(favorites.isEmpty)
        XCTAssertEqual(parameter(6, "favorites"), "true")
        do { _ = try await search(.added); XCTFail("Unsupported search") } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 10)
    }

    func testLibraryPagingPreservesAlbumOrderAndSkipsRepeatedSongs() async throws {
        let a = #"{"id":"a","title":"First","artist_name":"Band","album_title":"Album","album_id":"record01"}"#
        let b = #"{"id":"b","title":"Second","artist_name":"Band","album_title":"Album","album_id":"record01"}"#
        let session = try await fixture(providers, challenge, token, #"{"items":[\#(a)],"next":"n1"}"#,
            #"{"items":[\#(a)],"next":"n2"}"#, #"{"items":[\#(a),\#(b),\#(b)],"next":"n3"}"#).link(name: "TV") { _ in }
        let source = BrowseSource(.collection, detail: Pin(.album, "record01", "Record"))
        let page = try await source.load(session, layout: shortcutsLayout)
        let more = try await source.load(session, layout: shortcutsLayout, cursor: page.next, visibleTracks: page.tracks)
        XCTAssertEqual((page.tracks + more.tracks).map(\.id), ["a", "b"])
        XCTAssertEqual(more.next, "n3")
        XCTAssertEqual(calls.count, 6)
        for call in calls.dropFirst(3) {
            XCTAssertTrue(call.url!.absoluteString.contains("album_id=record01"))
            XCTAssertTrue(call.url!.absoluteString.contains("sort=album"))
        }
    }

    func testExplicitCatalogSearchGroupsPreviewsAndReplacesPartialResults() async throws {
        let data = #"{"artist_status":"ok","album_status":"partial","artists":[{"kind":"artist","musicbrainz_id":"11111111-1111-4111-8111-111111111111","title":"River","disambiguation":"Tokyo duo","in_library":true,"id":"band01"}],"albums":[{"kind":"album","artist":"River","title":"On tour","type_info":"EP","year":2024,"in_library":false}],"tracks":[{"kind":"track","artist":"River","title":"Local","in_library":true},{"kind":"track","title":"New song","artist":"River","in_library":false,"requested":true}]}"#
        let session = try await fixture(providers, challenge, token, data, #"{"artists":[],"albums":[],"tracks":[]}"#)
            .link(name: "TV") { _ in }
        let layout = shortcutsLayout
        let route = try XCTUnwrap(QuickMusic.catalog("  R+B  "))
        XCTAssertNil(route.searchHint)
        XCTAssertNil(QuickMusic.catalog("  "))
        XCTAssertNil(QuickMusic.catalog("https://example.invalid/song"))
        let hidden = try await route.load(session, layout: layout)
        XCTAssertTrue(hidden.isEmpty)
        XCTAssertEqual(calls.count, 3)
        let rows = try await route.load(session, layout: layout, includeSamples: true)
        XCTAssertEqual(rows.map(\.title), ["Artists", "Albums", "Tracks", "Browse by category", "Refresh results"])
        let buckets = try XCTUnwrap(calls.last?.url).absoluteString
        XCTAssertTrue(buckets.contains("scope=all"))
        let artists = try await XCTUnwrap(rows.first?.folder).load(session, layout: layout, includeSamples: true)
        XCTAssertEqual(artists.first?.detail, "Tokyo duo · In library")
        let artist = try await XCTUnwrap(artists.first?.folder).load(session, layout: layout, includeSamples: true)
        XCTAssertEqual(artist.first?.homePin?.key, "band01")
        let samples = try await XCTUnwrap(rows.first { $0.title == "Tracks" }?.folder)
            .load(session, layout: layout, includeSamples: true)
        XCTAssertEqual(samples.count, 1)
        XCTAssertEqual(samples.first?.sample?.title, "New song")
        XCTAssertNil(samples.first?.selection)
        XCTAssertTrue(route.completeTracks(samples).isEmpty)
        XCTAssertEqual(calls.count, 4)
        var history = QuickHistory()
        history.beginSearch()
        history.editQuery("R+B")
        history.remember(.catalog)
        history.open(route, rows: rows)
        let chooser = try XCTUnwrap(rows.first { $0.title == "Browse by category" }?.folder)
        let choices = try await chooser.load(session, layout: layout, includeSamples: true)
        XCTAssertEqual(choices.map(\.title), ["All artists", "All albums", "All tracks"])
        XCTAssertEqual(calls.count, 4)
        let refresh = try XCTUnwrap(rows.last?.folder)
        let empty = try await refresh.load(session, layout: layout, includeSamples: true)
        XCTAssertTrue(empty.isEmpty)
        history.open(refresh, rows: empty)
        XCTAssertTrue(history.back())
        XCTAssertEqual(history.current.destination([], station: false), .catalog)
        XCTAssertEqual(history.current.query, "R+B")
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testTVCatalogPagesReplaceLocalWindowsAndKeepPreviewRowsOutOfPlayback() async throws {
        let local = #"{"kind":"track","in_library":true,"id":"song01","title":"Live","artist":"River","track":{"album_id":"album01","album_title":"Disc","duration_seconds":162}}"#
        let sample = #"{"kind":"track","in_library":false,"title":"Unreleased","artist":"River"}"#
        let top = #"{"artists":[],"albums":[],"tracks":[\#(local)]}"#
        let hits = (Array(repeating: local, count: 23) + [sample]).joined(separator: ",")
        let first = #"{"bucket":"tracks","offset":0,"limit":24,"results":[\#(hits)]}"#
        let second = #"{"bucket":"tracks","offset":24,"limit":24,"results":[]}"#
        let session = try await fixture(providers, challenge, token, top, first, second, first).link(name: "TV") { _ in }
        let route = try XCTUnwrap(QuickMusic.catalog("River"))
        let layout = shortcutsLayout
        var history = QuickHistory()
        history.beginSearch()
        history.editQuery("River")
        history.remember(.catalog)
        let summary = try await route.load(session, layout: layout, includeSamples: true)
        history.open(route, rows: summary)
        XCTAssertEqual(summary.map(\.title), ["All tracks"])
        let category = try XCTUnwrap(summary.first?.folder)
        let hidden = try await category.load(session, layout: layout)
        XCTAssertTrue(hidden.isEmpty)
        XCTAssertEqual(calls.count, 4)
        let page = try await category.load(session, layout: layout, limit: 2, includeSamples: true)
        history.open(category, rows: page)
        XCTAssertEqual(page.first?.selection?.tracks.map(\.id), ["song01"])
        let more = try XCTUnwrap(page.last?.folder)
        let extra = try await more.load(session, layout: layout, includeSamples: true)
        history.open(more, rows: extra)
        XCTAssertEqual(extra.first?.sample?.title, "Unreleased")
        XCTAssertNil(extra.first?.selection)
        let next = try XCTUnwrap(extra.last?.folder)
        XCTAssertNil(next.searchHint)
        let last = try await next.load(session, layout: layout, includeSamples: true)
        history.open(next, rows: last)
        XCTAssertEqual(history.current.title, "Tracks · Page 2")
        XCTAssertEqual(last.map(\.title), ["Previous page"])
        let previous = try XCTUnwrap(last.first?.folder)
        let again = try await previous.load(session, layout: layout, includeSamples: true)
        history.open(previous, rows: again)
        XCTAssertEqual(again.map(\.title), ["Live", "Unreleased", "Next page"])
        XCTAssertTrue(history.back())
        XCTAssertEqual(history.current.rows.map(\.title), ["All tracks"])
        XCTAssertTrue(history.back())
        XCTAssertEqual(history.current.destination([], station: false), .catalog)
        XCTAssertEqual(calls.suffix(3).compactMap { URLComponents(url: $0.url!, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "offset" }?.value }, ["0", "24", "0"])
    }

    func testTVSongLinkOnlySendsCanonicalIDAndKeepsPreviewsOutOfQueue() async throws {
        let data = #"{"link":"read","tracks":[{"kind":"track","in_library":true,"id":"track01","title":"Here","artist":"Band","track":{"album_id":"album01","album_title":"Disc","duration_seconds":162}},{"kind":"track","in_library":false,"title":"Missing","artist":"Band"}]}"#
        let session = try await fixture(providers, challenge, token, data, #"{"link":"no_match"}"#)
            .link(name: "TV") { _ in }
        let input = "Private https://music.apple.com/JP/album/a/201?i=407&share=" + String(repeating: "x", count: 140)
        let route = try XCTUnwrap(QuickMusic.catalog(input))
        XCTAssertNil(QuickMusic.searchAll(input))
        XCTAssertNil(route.searchHint)
        var history = QuickHistory()
        history.beginSearch()
        history.editQuery(input)
        XCTAssertEqual(history.current.query, "https://music.apple.com/jp/song/407")
        let rows = try await route.load(session, layout: shortcutsLayout, includeSamples: true)
        XCTAssertEqual(rows.first?.selection?.tracks.map(\.id), ["track01"])
        XCTAssertEqual(rows.last?.sample?.title, "Missing")
        XCTAssertNil(rows.last?.selection)
        let request = try XCTUnwrap(calls.last?.url)
        let params = URLComponents(url: request, resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertEqual(params?.first { $0.name == "q" }?.value, "https://music.apple.com/jp/song/407")
        XCTAssertEqual(params?.first { $0.name == "buckets" }?.value, "tracks")
        history.remember(.catalog)
        history.open(route, rows: rows)
        XCTAssertTrue(history.back())
        XCTAssertEqual(history.current.destination([], station: false), .catalog)
        XCTAssertTrue(history.back())
        history.beginSearch()
        XCTAssertEqual(history.current.query, "")
        do {
            _ = try await route.load(session, layout: shortcutsLayout, includeSamples: true)
            XCTFail("No match should explain why the recording is missing")
        } catch let notice as QuickMenuNotice { XCTAssertTrue(notice.message.contains("No matching")) }
    }

    func testFollowedArtistKeepsLocalLibraryAccessAndCarSkipsCatalogOnlyShelves() async throws {
        let data = #"{"artists":[{"name":"Local","artist_mbid":"11111111-1111-4111-8111-111111111111","in_library":true,"local_id":"band01"},{"name":"Remote","artist_mbid":"22222222-2222-4222-8222-222222222222"}]}"#
        let session = try await fixture(providers, challenge, token, data, data).link(name: "TV") { _ in }
        let home = HomeLayout(recent: false, shelves: [.following, .loved, .concerts])
        let following = try XCTUnwrap(QuickMusic.shortcuts(home).first?.folder)
        let artists = try await following.load(session, layout: home, includeSamples: true)
        XCTAssertEqual(artists.map(\.title), ["Local", "Remote"])
        let actions = try await XCTUnwrap(artists.first?.folder).load(session, layout: home, includeSamples: true)
        XCTAssertEqual(actions.first?.title, "In your library")
        XCTAssertEqual(actions.first?.homePin?.key, "band01")
        let library = try await QuickMusic.library.load(session, layout: home)
        let carHome = try await XCTUnwrap(library.first { $0.title == "Home" }?.folder).load(session, layout: home)
        XCTAssertEqual(carHome.count, 1)
        let car = try await XCTUnwrap(carHome.first?.folder).load(session, layout: home)
        XCTAssertEqual(car.count, 1)
        XCTAssertEqual(car.first?.homePin?.key, "band01")
        XCTAssertEqual(calls.dropFirst(3).compactMap { $0.url?.path }, Array(repeating: "/dn/api/v3/following/artists", count: 2))
    }

    func testTVDiscoverChoicesFollowBothLayoutsWithoutFetchingOrEnteringTheCarMenu() async throws {
        let session = try await fixture(providers, challenge, token).link(name: "TV") { _ in }
        let home = HomeLayout(recent: false, shelves: [.told])
        let roots = QuickMusic.shortcuts(home)
        XCTAssertEqual(roots.first?.folder?.screen, .choices)
        let car = try await QuickMusic.library.load(session, layout: home)
        XCTAssertFalse(car.contains { $0.title == "Home" })
        var order = DiscoverLayout(order: "told")
        order.rename(.told, "Feedback")
        let discover = try XCTUnwrap(roots.first { $0.title == "Discover" }?.folder)
        let menu = try await discover.load(session, layout: home, discover: order)
        let board = try XCTUnwrap(menu.first?.folder)
        let hidden = try await board.load(session, layout: home)
        XCTAssertTrue(hidden.isEmpty)
        let visible = try await board.load(session, layout: home, includeSamples: true)
        XCTAssertEqual(visible.count, 1)
        let row = try XCTUnwrap(visible.first)
        XCTAssertEqual(row.title, "Feedback")
        XCTAssertEqual(row.folder?.screen, .choices)
        XCTAssertNil(row.selection)
        XCTAssertNil(row.homePin)
        XCTAssertEqual(calls.count, 3)
    }

    func testTVDiscoverFailureLeavesShortcutsAndRetryReplacesLocalWindows() async throws {
        let session = try await fixture(providers, challenge, token, "invalid", #"{"refreshing":true,"sections":[]}"#,
                                        "invalid", chartDoc).link(name: "TV") { _ in }
        let home = shortcutsLayout
        let order = DiscoverLayout(order: "year,requests,weekly_settings,top_picks")
        let discover = try XCTUnwrap(QuickMusic.shortcuts(home).first { $0.title == "Discover" }?.folder)
        let menu = try await discover.load(session, layout: home, discover: order)
        let board = try XCTUnwrap(menu.first?.folder)
        var history = QuickHistory()
        history.open(discover, rows: menu)
        let rows = try await board.load(session, layout: home, limit: 3, includeSamples: true)
        XCTAssertEqual(rows.map(\.title), ["Your Year", "Requests", "More"])
        history.open(board, rows: rows)
        let more = try XCTUnwrap(rows.last?.folder)
        let next = try await more.load(session, layout: home, includeSamples: true)
        XCTAssertEqual(next.map(\.title), ["Weekly settings", "Retry recommendations"])
        history.open(more, rows: next)
        let retry = try XCTUnwrap(next.last?.folder)
        let updating = try await retry.load(session, layout: home, includeSamples: true)
        XCTAssertEqual(updating.last?.detail, "Updating recommendations…")
        history.open(retry, rows: updating)
        let check = try XCTUnwrap(updating.last?.folder)
        do {
            _ = try await check.load(session, layout: home, includeSamples: true)
            XCTFail("A failed reload must leave the current menu intact")
        } catch {}
        let ready = try await check.load(session, layout: home, includeSamples: true)
        XCTAssertEqual(ready.map(\.title), ["Your Year", "Requests", "Weekly settings", "Top picks for you"])
        history.open(check, rows: ready)
        XCTAssertTrue(history.back())
        XCTAssertEqual(history.current.title, "Discover")
        XCTAssertEqual(calls.count, 7)
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" && $0.url?.path == "/dn/api/v3/discover" })
    }

    func testDiscoverNeverConcealsExpiredSignIn() async throws {
        let session = try await fixture(providers, challenge, token, "expired-session").link(name: "TV") { _ in }
        let home = shortcutsLayout
        let order = DiscoverLayout(order: "requests,top_picks")
        let discover = try XCTUnwrap(QuickMusic.shortcuts(home).first { $0.title == "Discover" }?.folder)
        let menu = try await discover.load(session, layout: home, discover: order)
        let board = try XCTUnwrap(menu.first?.folder)
        do {
            _ = try await board.load(session, layout: home, includeSamples: true)
            XCTFail("Expected sign-out")
        } catch DNError.signedOut {}
    }

    func testTVAccountPanelsKeepFilterOrderAndLabelsAndStayOutOfCars() async throws {
        let session = try await fixture(providers, challenge, token).link(name: "TV") { _ in }
        let home = HomeLayout(recent: false, shelves: [.requests])
        var filter = FilteredSection()
        filter.name = "My songs"
        filter.home = SectionSlot()
        filter.home?.after = 1
        let roots = QuickMusic.shortcuts(home, filters: [filter])
        XCTAssertEqual(roots.first?.folder?.screen, .requests)
        XCTAssertEqual(roots.dropFirst().first?.title, "My songs")
        var order = DiscoverLayout(order: "weekly_settings,requests,year")
        order.rename(.year, "Recap")
        let discover = try XCTUnwrap(roots.first { $0.title == "Discover" }?.folder)
        let menu = try await discover.load(session, layout: home, discover: order)
        let board = try XCTUnwrap(menu.first?.folder)
        let hidden = try await board.load(session, layout: home)
        XCTAssertTrue(hidden.isEmpty)
        let rows = try await board.load(session, layout: home, includeSamples: true)
        XCTAssertEqual(rows.map(\.title), ["Weekly settings", "Requests", "Recap"])
        XCTAssertEqual(rows.compactMap { $0.folder?.screen }, [.weeklySettings, .requests, .year])
        XCTAssertTrue(rows.allSatisfy { $0.selection == nil && $0.homePin == nil })
        XCTAssertEqual(calls.count, 3)
    }

    func testHomeShortcutFocusSurvivesFirstPinAndLastUnpin() throws {
        var home = HomeLayout(recent: false, shelves: [.groups, .loved])
        let song = QuickMusic.fromSong(Track(id: "song", title: "Playing", artistName: "Band", albumId: "", albumTitle: ""))
        let before = [song] + QuickMusic.shortcuts(home)
        home.toggle(Pin(.radio, "artist:11111111-1111-4111-8111-111111111111", "Band"))
        let after = [song] + QuickMusic.shortcuts(home)
        XCTAssertEqual(before[1].title, "Listening groups")
        XCTAssertEqual(after[1].title, "Pinned to Home")
        func back(_ rows: [QuickRow], _ index: Int) throws -> QuickPage {
            var history = QuickHistory()
            history.rememberRow(index, rows: rows)
            history.open(try XCTUnwrap(rows[index].folder), rows: [])
            XCTAssertTrue(history.back())
            return history.current
        }
        XCTAssertEqual(try back(before, 1).destination(after, station: false), .row(2))
        XCTAssertEqual(try back(after, 2).destination(before, station: false), .row(1))
        XCTAssertEqual(try back(before, 0).destination(after, station: false), .row(0))
        XCTAssertEqual(try back(after, 1).destination(before, station: false), .row(1))
    }

    func testTVListeningGroupsResolveArtistIdentityOnlyWhenOpened() async throws {
        let first = "11111111-1111-4111-8111-111111111111"
        let second = "22222222-2222-4222-8222-222222222222"
        let groups = #"""
        {"updating":false,"groups":[
            {"anchor_name":"Missing","share":0.25,"artists":[]},
            {"anchor_name":"Soul","share":0.75,"artists":[
                {"artist_mbid":"\#(first)","name":"Band","plays":1},
                {"artist_mbid":"\#(second)","name":"Band","plays":5,"imported_listens":3},
                {"artist_mbid":"\#(second)","name":"Duplicate"},{"artist_mbid":"invalid","name":"Bad"}]}]}
        """#
        let session = try await fixture(providers, challenge, token, groups, #"{"updating":true,"groups":[]}"#,
                                        #"{"updating":false,"groups":[]}"#).link(name: "TV") { _ in }
        let home = HomeLayout(recent: false, shelves: [.taste, .groups])
        let roots = QuickMusic.shortcuts(home)
        XCTAssertEqual(roots.prefix(2).map(\.title), ["Your taste", "Listening groups"])
        let car = try await QuickMusic.library.load(session, layout: home)
        XCTAssertFalse(car.contains { $0.title == "Home" })
        var order = DiscoverLayout(order: "taste,taste_groups")
        order.rename(.groups, "Scenes")
        let discover = try XCTUnwrap(roots.first { $0.title == "Discover" }?.folder)
        let menu = try await discover.load(session, layout: home, discover: order)
        let board = try XCTUnwrap(menu.first?.folder)
        let hidden = try await board.load(session, layout: home)
        XCTAssertTrue(hidden.isEmpty)
        let options = try await board.load(session, layout: home, includeSamples: true)
        XCTAssertEqual(options.map(\.title), ["Your taste", "Scenes"])
        XCTAssertEqual(options.last?.folder?.title, "Scenes")
        let taste = try await XCTUnwrap(options.first?.folder).load(session, layout: home, includeSamples: true)
        XCTAssertEqual(taste.map(\.title), ["Listening groups", "Artists you love", "What you told Discover"])
        XCTAssertEqual(taste.last?.folder?.screen, .choices)
        XCTAssertEqual(calls.count, 3)
        let rows = try await XCTUnwrap(options.last?.folder).load(session, layout: home, includeSamples: true)
        XCTAssertEqual(rows.map(\.title), ["Soul"])
        XCTAssertEqual(rows.first?.detail, "75% of picks")
        let members = try await XCTUnwrap(rows.first?.folder).load(session, layout: home, includeSamples: true)
        XCTAssertEqual(members.map(\.detail), ["1 play", "5 plays · 3 imported"])
        XCTAssertTrue(members.allSatisfy { $0.selection == nil && $0.homePin == nil })
        let actions = try await XCTUnwrap(members.last?.folder).load(session, layout: home, includeSamples: true)
        XCTAssertEqual(actions.first?.homePin?.key, "artist:" + second)
        XCTAssertTrue(actions.contains { $0.title == "Top songs" })
        XCTAssertEqual(calls.count, 4)
        do {
            _ = try await XCTUnwrap(taste.first?.folder).load(session, layout: home, includeSamples: true)
            XCTFail("Missing update notice")
        } catch let notice as QuickMenuNotice { XCTAssertTrue(notice.message.contains("updating")) }
        let empty = try await XCTUnwrap(roots[1].folder).load(session, layout: home, includeSamples: true)
        XCTAssertTrue(empty.isEmpty)
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" && $0.url?.path == "/dn/api/v3/discover/taste" })
    }

    func testTVLovedArtistChartKeepsPreviewsOutOfPlayback() async throws {
        let artist = "11111111-1111-4111-8111-111111111111"
        let group = "22222222-2222-4222-8222-222222222222"
        let session = try await fixture(providers, challenge, token,
            #"{"limit":10,"items":[{"artist_mbid":"\#(artist)","artist_name":"Band","stated_at":1}]}"#,
            #"{"songs":[{"title":"One","release_group_mbid":"\#(group)","track_number":1},{"title":"Clip","release_group_mbid":"\#(group)","track_number":2},{"title":"Two","release_group_mbid":"\#(group)","track_number":3}]}"#,
            #"{"items":[{"source":"local","release_group_mbid":"\#(group)","track_number":3,"track_source_id":"b"},{"source":"remote","release_group_mbid":"\#(group)","track_number":2,"track_source_id":"bad"},{"source":"local","release_group_mbid":"\#(group)","track_number":1,"track_source_id":"a"}]}"#,
            #"{"albums":[],"needs_account":["listenbrainz"]}"#).link(name: "TV") { _ in }
        let home = HomeLayout(shelves: [.loved])
        let folder = try XCTUnwrap(QuickMusic.shortcuts(home).first?.folder)
        let artists = try await folder.load(session, layout: home, includeSamples: true)
        XCTAssertEqual(artists.map(\.title), ["Band"])
        let actions = try await XCTUnwrap(artists.first?.folder).load(session, layout: home, includeSamples: true)
        XCTAssertEqual(actions.first?.homePin?.key, "artist:" + artist)
        XCTAssertEqual(calls.count, 4)
        let top = try XCTUnwrap(actions.first { $0.title == "Top songs" }?.folder)
        let rows = try await top.load(session, layout: home, includeSamples: true)
        XCTAssertEqual(rows.map(\.title), ["One", "Clip", "Two"])
        XCTAssertNil(rows[1].selection)
        XCTAssertEqual(rows[1].sample?.artist, "Band")
        XCTAssertEqual(rows[2].selection?.index, 1)
        XCTAssertEqual(top.completeTracks(rows).map(\.id), ["a", "b"])
        XCTAssertEqual(calls[4].url?.path, "/dn/api/v3/artists/" + artist + "/top-songs")
        do {
            _ = try await XCTUnwrap(actions.first { $0.title == "Top albums" }?.folder).load(session, layout: home, includeSamples: true)
            XCTFail("Missing chart notice")
        } catch let notice as QuickMenuNotice { XCTAssertTrue(notice.message.contains("account")) }
    }

    func testTVConcertOpensArtistThenPagesReleasesAndResolvesLibraryAlbum() async throws {
        let artist = "11111111-1111-4111-8111-111111111111"
        let group = "22222222-2222-4222-8222-222222222222"
        let session = try await fixture(providers, challenge, token,
            #"{"items":[{"artist_mbid":"\#(artist)","artist_name":"Band","event_name":"Live","city":"Tokyo","source":"jambase"}]}"#,
            #"{"albums":[{"title":"Clip","in_library":false}],"has_more":true,"next_offset":100}"#,
            #"{"offset":100,"albums":[{"id":"\#(group)","title":"Record","in_library":true}]}"#,
            #"{"items":[{"album_id":"local","release_group_mbid":"\#(group)"}]}"#,
            #"{"items":[{"id":"song","title":"Track","artist_name":"Band","album_id":"local","album_title":"Record"}]}"#
        ).link(name: "TV") { _ in }
        let home = HomeLayout(shelves: [.concerts])
        let root = try XCTUnwrap(QuickMusic.shortcuts(home).first?.folder)
        let events = try await root.load(session, layout: home, includeSamples: true)
        XCTAssertEqual(events.first?.title, "Live")
        XCTAssertEqual(events.first?.detail, "JamBase · Band · Tokyo")
        let actions = try await XCTUnwrap(events.first?.folder).load(session, layout: home, includeSamples: true)
        let albums = try XCTUnwrap(actions.first { $0.title == "Albums" }?.folder)
        let first = try await albums.load(session, layout: home, includeSamples: true)
        XCTAssertEqual(first.first?.sample?.title, "Clip")
        let second = try await XCTUnwrap(first.last?.folder).load(session, layout: home, includeSamples: true)
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("offset=100"))
        XCTAssertNil(second.first?.sample)
        let tracks = try await XCTUnwrap(second.first?.folder).load(session, layout: home, includeSamples: true)
        XCTAssertEqual(tracks.first?.selection?.song.id, "song")
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("album_id=local"))
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testMoreKeepsEarlierSongsThroughOverlappingSearchPages() async throws {
        let first = #"{"items":[{"id":"a","title":"First","artist_name":"Band","album_title":"Album","album_id":"x"}],"next":"1"}"#
        let repeatPage = first.replacingOccurrences(of: #""next":"1""#, with: #""next":"2""#)
        let second = #"{"items":[{"id":"b","title":"Second","artist_name":"Band","album_title":"Album","album_id":"x"}],"next":"3"}"#
        let last = #"{"items":[{"id":"a","title":"First","artist_name":"Band","album_title":"Album","album_id":"x"},{"id":"c","title":"Third","artist_name":"Band","album_title":"Album","album_id":"x"}]}"#
        let session = try await fixture(providers, challenge, token, first, repeatPage, second, last).link(name: "TV") { _ in }
        let rows = try await QuickMusic.search("Band", in: .favorites).load(session, layout: shortcutsLayout)
        let next = try await XCTUnwrap(rows.last?.folder).load(session, layout: shortcutsLayout)
        XCTAssertEqual(next.map(\.title), ["Second", "More"])
        let middle = try XCTUnwrap(next.first?.selection)
        XCTAssertEqual(middle.next?.cursor, "3")
        XCTAssertEqual(middle.index, 1)
        let end = try await XCTUnwrap(next.last?.folder).load(session, layout: shortcutsLayout)
        XCTAssertEqual(end.map(\.title), ["Third"])
        let selected = try XCTUnwrap(end.first?.selection)
        XCTAssertEqual(selected.tracks.map(\.id), ["a", "b", "c"])
        XCTAssertEqual(selected.index, 2)
        XCTAssertNil(selected.next)
        XCTAssertEqual(middle.tracks.map(\.id), ["a", "b"])
        for call in calls.dropFirst(3) {
            XCTAssertTrue(call.url!.absoluteString.contains("favorites=true"))
            XCTAssertTrue(call.url!.absoluteString.contains("q=Band"))
        }
    }

    func testMoreStopsAfterFourEmptyHomePagesAndResumes() async throws {
        let row = #"{"id":"a","title":"Song","artist_name":"Band","album_title":"Album","album_id":"x"}"#
        func page(_ cursor: Int) -> String { #"{"items":[\#(row)],"next":"\#(cursor)"}"# }
        let last = #"{"items":[{"id":"b","title":"Second","artist_name":"Band","album_title":"Album","album_id":"x"}]}"#
        let session = try await fixture(providers, challenge, token, page(1), page(2), page(3), page(4), page(5), last)
            .link(name: "TV") { _ in }
        let folder = try XCTUnwrap(QuickMusic.shortcuts(shortcutsLayout).first { $0.title == HomeShelf.rated.title }?.folder)
        let rows = try await folder.load(session, layout: shortcutsLayout)
        let paused = try await XCTUnwrap(rows.last?.folder).load(session, layout: shortcutsLayout)
        XCTAssertEqual(paused.map(\.title), ["More"])
        XCTAssertEqual(calls.count, 8)
        let end = try await XCTUnwrap(paused.first?.folder).load(session, layout: shortcutsLayout)
        XCTAssertEqual(end.first?.selection?.tracks.map(\.id), ["a", "b"])
        XCTAssertEqual(end.first?.selection?.index, 1)
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("after=5"))
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("rating=4"))
    }

    func testQuickSearchAndQueueUseSameQueryAndCursor() async throws {
        let one = #"{"items":[{"id":"a","title":"Song","artist_name":"Band","album_title":"Album","album_id":"a"}],"next":"n+1"}"#
        let two = #"{"items":[{"id":"b","title":"Song","artist_name":"Band","album_title":"Album","album_id":"a"}]}"#
        let session = try await fixture(providers, challenge, token, one, two, two).link(name: "TV") { _ in }
        let page = try await QuickMusic.search("  A & B  ").load(session, layout: shortcutsLayout)
        let queue = try await XCTUnwrap(page.first?.selection?.next).load(session)
        let more = try await XCTUnwrap(page.last?.folder).load(session, layout: shortcutsLayout)
        XCTAssertEqual(queue.items.first?.id, more.first?.selection?.song.id)
        for call in calls.dropFirst(3) {
            let query = URLComponents(url: try XCTUnwrap(call.url), resolvingAgainstBaseURL: false)?.queryItems
            XCTAssertEqual(query?.first { $0.name == "q" }?.value, "A & B")
        }
        let lastURL = try XCTUnwrap(calls.last?.url)
        let lastQuery = URLComponents(url: lastURL, resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertEqual(lastQuery?.first { $0.name == "after" }?.value, "n+1")
        do {
            _ = try await QuickMusic.search(" ").load(session, layout: shortcutsLayout)
            XCTFail("Empty query")
        } catch DNError.invalidResponse {}
    }
}
