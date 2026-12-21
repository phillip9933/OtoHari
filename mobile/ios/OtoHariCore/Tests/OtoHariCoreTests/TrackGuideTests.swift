import XCTest
@testable import OtoHariCore

final class TrackGuideClientTests: ClientFixture {
    private let mixedStation = """
    {"sections":[{"key":"radio_sections","content":{"shape":"shelves","shelves":[{
            "title":"Radio: Sundown","radio_seed_type":"genre","radio_seed_id":"Jazz",
            "items":[
                {"kind":"genre","name":"Cool jazz"},
                {"kind":"artist","name":"Miles","in_library":true,"local_id":"a"},
                {"kind":"track","title":"Dawn","artist_name":"June"},
                {"kind":"album","title":"Dusk","artist_name":"June","in_library":true,"local_id":"album1"},
                {"kind":"album","title":"Another Dusk","artist_name":"Miles","in_library":true,"local_id":"album2"},
                {"kind":"album","title":"Unlinked","artist_name":"June"},
                {"kind":"album","title":"Duplicate","in_library":true,"local_id":"album1"},
                {"kind":"artist","name":"Duplicate artist","in_library":true,"local_id":"a"},
                {"kind":"track","title":"Dawn","artist_name":"Miles"}
            ]}]}}]}
    """

    func testStationGroupsKeepTrackOccurrencesAndDoNotReorderCharts() async throws {
        let api = try await fixture(providers, challenge, token, mixedStation).link(name: "TV") { _ in }
        let home = try await api.homePicks([.stations])
        let station = try XCTUnwrap(home.stations.first)
        let page = try await api.guidePage(station)
        XCTAssertEqual(page.items.map(\.title), ["Dusk", "Another Dusk", "Dawn", "Dawn", "Miles", "Cool jazz", "Unlinked"])
        XCTAssertEqual(page.items.indices.map { page.heading(at: $0) },
                       ["Albums", nil, "Tracks", nil, "Artists", "Genres", "Other recommendations"])
        XCTAssertEqual(page.heading(at: 2, language: .ja), "曲")
        XCTAssertNil(page.heading(at: -1))
        XCTAssertNil(page.heading(at: page.items.count))
        guard page.items.count == 7 else { return }
        XCTAssertEqual(page.items[2].subtitle, "June")
        XCTAssertEqual(page.items[3].subtitle, "Miles")
        XCTAssertTrue(page.items[2].canLookUp)
        let chart = try await api.guidePage(DiscoverGuide(title: "Chart", items: station.items))
        XCTAssertEqual(chart.items.first?.title, "Cool jazz")
        XCTAssertEqual(chart.items.count, 9)
        XCTAssertNil(chart.heading(at: 0))
        XCTAssertEqual(calls.count, 4)
    }

    func testHomeGuidesUseOneDiscoverReadAndRefreshIndependently() async throws {
        let session = try await fixture(providers, challenge, token, guideDocument, #"{"sections":[]}"#).link(name: "TV") { _ in }
        let order: [HomeShelf] = [.highlights, .stations]
        let home = try await session.homePicks(order)
        XCTAssertEqual(home.visible, order)
        XCTAssertEqual(calls.count, 4)
        XCTAssertEqual(home.picks.first?.pin, home.stations.first?.station)
        XCTAssertTrue(home.picks.first?.art.parts.isEmpty == false)
        XCTAssertTrue(home.highlights.contains { $0.releases })
        let fresh = home.replacing(try await session.homePicks([.highlights]))
        XCTAssertTrue(fresh.highlights.isEmpty)
        XCTAssertEqual(fresh.visible, [.stations])
        XCTAssertEqual(home.stations.first?.station, fresh.stations.first?.station)
    }

    func testDiscoverOrderKeepsStationSeparateFromRecommendations() async throws {
        let api = try await fixture(providers, challenge, token, guideDocument).link(name: "TV") { _ in }
        let page = try await BrowseSource(.discover).load(api, layout: HomeLayout())
        var layout = DiscoverLayout(order: "gaps_in_your_artists,radio_sections,new_from_your_artists,suggestions")
        let rows = layout.rows(page.picks, page.guides)
        XCTAssertEqual(layout.sections, rows.map(\.block))
        guard rows.count == 4 else { return XCTFail("Expected four independent sections") }
        XCTAssertEqual(rows[0].guides.first?.hint, "Release")
        XCTAssertNil(rows[0].guides.first?.items.first?.local)
        XCTAssertEqual(rows[1].rows.first?.pin, page.guides.first?.station)
        XCTAssertTrue(try XCTUnwrap(rows[2].guides.first).releases)
        XCTAssertFalse(try XCTUnwrap(rows[3].guides.first?.items.first).canPlay)
        XCTAssertEqual(rows.flatMap(\.guides).count, 3)
        layout.toggle(.stations)
        XCTAssertTrue(layout.rows(page.picks, page.guides).flatMap(\.rows).isEmpty)
        XCTAssertEqual(calls.count, 4)
    }

    private var charts: String { """
{
 "sections":[
  {"key":"weekly_exploration","content":{"shape":"weekly","weekly":{"title":"Mix","tracks":[
    {"title":"Song","artist_name":"Artist","recording_mbid":"5E23BAEC-7626-4D0F-A73A-5A41D51CEB74",
     "release_group_mbid":"12345678-1234-1234-1234-123456789abc","cover_url":"https://external.invalid/song"},
    {"title":"Next","artist_name":"Others","recording_mbid":"bad"}]}}},
  {"key":"top_picks","content":{"shape":"picks","picks":{"title":"Mix","items":[
    {"album":{"title":"New","artist_name":"Artist","in_library":false},"reason":"Your picks"}]}}},
  {"key":"globally_trending","content":{"shape":"shelf","shelf":{"title":"Mix","items":[
    {"kind":"artist","local_id":"band","in_library":true,"name":"Band"}]}}},
  {"key":"future","content":{"shape":"shelf","shelf":{"title":"Mix","items":[
    {"kind":"artist","name":"Other"}]}}}
 ]
}
""" }

    func testSelectedChartsShareOneReadAndRetainOrderThroughRefresh() async throws {
        let session = try await fixture(providers, challenge, token, charts, #"{"sections":[]}"#).link(name: "TV") { _ in }
        let shelves: [HomeShelf] = [.worldwide, .topPicks, .highlights, .exploration]
        let first = try await session.homeBoard(shelves + [.gaps])
        XCTAssertEqual(calls.count, 4)
        XCTAssertEqual(shelves, first.visible)
        XCTAssertEqual(first.highlights.map(\.hint), ["Other"])
        XCTAssertEqual(first.guides(.worldwide).first?.hint, "Band")
        XCTAssertEqual(first.guides(.topPicks).first?.items.first?.note, "Your picks")
        let refresh = try await first.replacing(session.homePicks([.topPicks]))
        XCTAssertEqual(shelves.filter { $0 != .topPicks }, refresh.visible)
        XCTAssertEqual(refresh.highlights.map(\.hint), ["Other"])
        XCTAssertEqual(refresh.guides(.exploration).first?.hint, "Song · Next")
    }

    func testDedicatedChartsKeepCatalogAndLocalResultsSeparate() async throws {
        let session = try await fixture(providers, challenge, token, charts, #"{"items":[{"id":"file","title":"Song","artist_name":"Artist","album_id":"album","album_title":"Album","recording_mbid":"5e23baec-7626-4d0f-a73a-5a41d51ceb74"}]}"#).link(name: "TV") { _ in }
        let page = try await BrowseSource(.discover).load(session, layout: HomeLayout())
        let standard = DiscoverLayout().rows(page.picks, page.guides)
        XCTAssertEqual(standard.flatMap(\.rows).map { $0.pin.key }, ["band"])
        XCTAssertEqual(standard.flatMap(\.guides).count, 3)
        let layout = DiscoverLayout(order: "top_picks,globally_trending,from_your_shelves,suggestions,weekly_exploration")
        let rows = layout.rows(page.picks, page.guides)
        XCTAssertEqual(rows.map(\.block), layout.sections.filter { $0 != .albums })
        XCTAssertEqual(rows.flatMap(\.guides).map(\.hint), ["New", "Band", "Other", "Song · Next"])
        let chart = try XCTUnwrap(rows.last?.guides.first)
        XCTAssertTrue(chart.preview(capacity: 0).cards.isEmpty)
        let tile = try XCTUnwrap(chart.preview(capacity: 1).cards.first)
        XCTAssertEqual(tile.tile, "group:12345678-1234-1234-1234-123456789abc")
        let song = try XCTUnwrap(tile.guide?.items.first)
        XCTAssertTrue(song.canLookUp)
        XCTAssertFalse(song.canPlay)
        XCTAssertFalse(try XCTUnwrap(chart.items.last).canLookUp)
        XCTAssertEqual(calls.count, 4)
        let result = try await session.guideTrack(song)
        XCTAssertEqual(result?.id, "file")
        XCTAssertEqual(calls.count, 5)
    }

    private var guideDocument: String { """
{
  "sections": [
    {
      "key": "radio_sections",
      "content": {
        "shape": "shelves",
        "shelves": [
          {
            "title": "Radio: Station",
            "radio_seed_id": "R&B",
            "radio_seed_type": "genre",
            "fallback_message": "Based on your listens",
            "source": "local",
            "type": "tracks",
            "items": [
              {
                "kind": "album",
                "musicbrainz_id": "12345678-1234-1234-1234-123456789abc",
                "title": "Release",
                "artist_name": "Artist",
                "requested": false,
                "in_library": false,
                "local_id": "untrusted",
                "cover_url": "https://outside.invalid/test"
              },
              {
                "kind": "track",
                "title": "Song",
                "artist_name": "Artist",
                "album_name": "Album",
                "musicbrainz_id": "12345678-1234-1234-1234-123456789abc",
                "local_album_id": "album"
              },
              {
                "kind": "genre",
                "name": "Rock"
              },
              {
                "kind": "artist",
                "name": "Artist",
                "musicbrainz_id": "12345678-1234-1234-1234-123456789abc"
              },
              {
                "kind": "future"
              }
            ]
          }
        ]
      }
    },
    {
      "content": {
        "shape": "gaps",
        "gaps": [
          {
            "album": {
              "kind": "album",
              "musicbrainz_id": "12345678-1234-1234-1234-123456789abc",
              "title": "Release",
              "artist_name": "Artist",
              "requested": false,
              "in_library": false,
              "local_id": "untrusted",
              "cover_url": "https://outside.invalid/test"
            },
            "reason": "Missing",
            "held": [
              {
                "title": "Earlier"
              }
            ]
          }
        ]
      }
    },
    {
      "content": {
        "shape": "new_releases",
        "new_releases": {
          "releases": [
            {
              "album": {
                "kind": "album",
                "musicbrainz_id": "12345678-1234-1234-1234-123456789abc",
                "title": "Release",
                "artist_name": "Artist",
                "requested": false,
                "in_library": false,
                "local_id": "untrusted",
                "cover_url": "https://outside.invalid/test"
              },
              "secondary_kind": "Live"
            }
          ]
        }
      }
    },
    {
      "content": {
        "shape": "shelf",
        "shelf": {
          "title": "External",
          "source": "external",
          "type": "tracks",
          "items": [
            {
              "kind": "track",
              "title": "Song",
              "artist_name": "Artist",
              "album_name": "Album",
              "musicbrainz_id": "12345678-1234-1234-1234-123456789abc",
              "local_album_id": "album"
            }
          ]
        }
      }
    },
    {
      "content": {
        "shape": "future"
      }
    }
  ]
}
""" }
    private var sameTitle: String { #"{"items":[{"id":"wrong","title":"Song","artist_name":"Artist","album_title":"Album","album_id":"album","recording_mbid":"cba987654321-4321-4321-4321-87654321"}],"next":"1"}"# }
    private var wrongAlbum: String { #"{"items":[{"id":"other","title":"Song","artist_name":"Artist","album_title":"Album","album_id":"other","recording_mbid":"12345678-1234-1234-1234-123456789abc"}],"next":"2"}"# }
    private var correct: String { #"{"items":[{"id":"file","title":"Song","artist_name":"Artist","album_title":"Album","album_id":"album","recording_mbid":"12345678-1234-1234-1234-123456789abc"}],"next":null}"# }
    private var missing: String { #"{"items":[{"id":"wrong","title":"Song","artist_name":"Artist","album_title":"Album","album_id":"album","recording_mbid":""}],"next":null}"# }
    private var releases: String { #"{"items":[{"album":{"kind":"album","musicbrainz_id":"12345678-1234-1234-1234-123456789abc","title":"Release","artist_name":"Artist","requested":false,"in_library":false,"local_id":"untrusted","cover_url":"https://outside.invalid/test"},"reason":"Tour"}],"next_cursor":"A+/B","total":2}"# }
    private var last: String { #"{"items":[{"album":{"kind":"album","musicbrainz_id":"12345678-1234-1234-1234-123456789abc","title":"Release","artist_name":"Artist","requested":false,"in_library":true,"local_id":"saved","cover_url":"https://outside.invalid/test"}}],"next_cursor":null,"total":2}"# }

    func testStationContextUsesOneReadAndDoesNotAssumeOwnership() async throws {
        let session = try await fixture(providers, challenge, token, guideDocument).link(name: "TV") { _ in }
        let page = try await BrowseSource(.discover).load(session, layout: HomeLayout())
        XCTAssertEqual(page.picks.count, 1)
        let pick = try XCTUnwrap(page.picks.first)
        XCTAssertEqual(pick.pin.kind, .radio)
        XCTAssertEqual(pick.art.parts, ["group:12345678-1234-1234-1234-123456789abc"])
        let station = try XCTUnwrap(page.guides.first)
        XCTAssertEqual(pick.pin, station.station)
        XCTAssertEqual(station.title, "Station")
        XCTAssertEqual(station.notice, "Based on your listens")
        XCTAssertEqual(station.items.count, 4)
        XCTAssertEqual(station.items.last?.artist?.name, "Artist")
        XCTAssertEqual(station.items[2].local?.kind, .genre)
        XCTAssertTrue(station.items[1].canPlay)
        XCTAssertNil(station.items.first?.album?.albumID)
        XCTAssertTrue(station.items.first?.album?.sample.requestable == true)
        XCTAssertEqual(page.guides[1].items.first?.note, "Missing · You have Earlier")
        XCTAssertTrue(page.guides[2].releases)
        let remote = try XCTUnwrap(page.guides.last?.items.first)
        XCTAssertFalse(remote.canPlay)
        XCTAssertEqual(remote.trackPreview?.kind, .track)
        let track = try await session.guideTrack(remote)
        XCTAssertNil(track)
        XCTAssertEqual(calls.count, 4)
    }

    func testWeeklyUntaggedSongsSearchOnlyAfterSelectionAndCheckEveryPage() async throws {
        let week = #"{"sections":[{"key":"weekly_exploration","content":{"shape":"weekly","weekly":{"tracks":[            {"title":"Café + One","artist_name":"Band","album_name":"Live"},            {"title":"Café + One","artist_name":"Band","album_name":"Studio"},            {"title":"Café + One","artist_name":"Band","album_name":"Live"},            {"title":"No credit"},{"title":"Broken","artist_name":"Band","recording_mbid":"invalid"}        ]}}}]}"#
        let page = #"{"items":[{"id":"studio","title":"Café + One","artist_name":"Band","album_title":"Studio","album_id":"two"},          {"id":"other","title":"Café + One","artist_name":"Another","album_title":"Live","album_id":"three"}],"next":"B+/="}"#
        let last = #"{"items":[{"id":"stage","title":" CAFE\u0301 + One ","artist_name":"","album_artist_name":"BAND","album_title":"live","album_id":"one","duration_seconds":123}]}"#
        let session = try await fixture(providers, challenge, token, week, page, last).link(name: "TV") { _ in }
        let home = try await session.homePicks([.exploration])
        let rows = try XCTUnwrap(home.guides(.exploration).first).items
        XCTAssertEqual(rows.map(\.canLookUp), [true, true, true, false, false])
        XCTAssertNotNil(rows.first?.trackPreview)
        XCTAssertEqual(calls.count, 4)
        let batch = try XCTUnwrap(GuideBatch.choices(rows).first)
        let result = try await batch.resolve(session)
        XCTAssertEqual(result.map(\.id), ["stage", "studio", "stage"])
        XCTAssertEqual(result.first?.durationSeconds, 123)
        XCTAssertEqual(calls.count, 6)
        let url = try XCTUnwrap(calls.last?.url)
        XCTAssertEqual(url.path, "/dn/api/v3/library/tracks")
        let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertEqual(items?.first { $0.name == "q" }?.value, "Café + One")
        XCTAssertEqual(items?.first { $0.name == "after" }?.value, "B+/=")
    }

    func testChartPrefersRecordingAndSkipsConflictsDuplicatesAndIncompletePages() async throws {
        let id = "514914c2-19cb-4909-930b-c271b6d672af"
        let group = "12345678-1234-1234-1234-123456789abc"
        let document = #"{"sections":[{"key":"globally_trending","content":{"shape":"shelf","shelf":{          "source":"listenbrainz","type":"tracks","items":[{"kind":"track","title":"Song","artist_name":"Band",          "album_name":"Live","musicbrainz_id":"\#(id)","release_group_mbid":"\#(group)"}]}}}]}"#
        let page = #"{"items":[{"id":"one","title":"Song","artist_name":"Band","album_id":"record","album_title":"Live"}]}"#
        let next = String(page.dropLast()) + #","next":"two"}"#
        func tag(_ key: String, _ value: String) -> String {
            page.replacingOccurrences(of: #""id":"one""#, with: #""id":"tagged","\#(key)":"\#(value)""#)
        }
        let session = try await fixture(providers, challenge, token, document, next, tag("recording_mbid", id),
            page, tag("recording_mbid", group), tag("release_group_mbid", id), next,
            page.replacingOccurrences(of: "one", with: "copy"), next, #"{"items":[],"next":"more"}"#)
            .link(name: "TV") { _ in }
        let home = try await session.homePicks([.worldwide])
        let song = try XCTUnwrap(home.guides(.worldwide).first?.items.first)
        XCTAssertFalse(song.canPlay)
        XCTAssertTrue(song.canLookUp)
        let exact = try await session.guideTrack(song)
        let fallback = try await session.guideTrack(song)
        XCTAssertEqual(exact?.id, "tagged")
        XCTAssertEqual(fallback?.id, "one")
        for _ in 0..<4 {
            let conflict = try await session.guideTrack(song)
            XCTAssertNil(conflict)
        }
    }

    func testBatchUsesAlbumOnceAndSkipsAmbiguousAndRemoteTracks() async throws {
        let first = correct.replacingOccurrences(of: "null", with: "\"more\"")
        let second = correct.replacingOccurrences(of: "\"file\"", with: "\"copy\"")
        let session = try await fixture(providers, challenge, token, guideDocument, correct, first, second)
            .link(name: "TV") { _ in }
        let guides = try await BrowseSource(.discover).load(session, layout: HomeLayout()).guides
        let item = guides[0].items[1]
        let remote = try XCTUnwrap(guides.last?.items.first)
        XCTAssertTrue(GuideBatch.choices([remote, item]).isEmpty)
        let other = ExploreItem(title: "Other", subtitle: "", local: item.local, song: GuideSong(artist: "", album: "", recording: "514914c2-19cb-4909-930b-c271b6d672af"))
        let batch = try XCTUnwrap(GuideBatch.choices([item, remote, other, item]).first)
        XCTAssertEqual(batch.count, 3)
        XCTAssertEqual(GuideBatch.choices(Array(repeating: item, count: 26)).map(\.count), [25, 1])
        let pages = GuideBatch.choices(Array(repeating: item, count: 26))
        XCTAssertEqual(pages.last?.label(.ja), "ライブラリで曲を探す · 26")
        XCTAssertEqual(pages.first?.label(.fr), "Trouver des titres en bibliothèque · 1–25")
        for state in [DeckRefresh.ready, .building, .disabled, .failed] {
            XCTAssertEqual(state.label(.en), state.rawValue)
            XCTAssertNotEqual(state.label(.en), state.label(.ja))
        }
        XCTAssertEqual(calls.count, 4)
        let songs = try await batch.resolve(session)
        XCTAssertEqual(songs.map(\.id), ["file", "file"])
        XCTAssertEqual(calls.count, 5)
        let ambiguous = try await batch.resolve(session)
        XCTAssertTrue(ambiguous.isEmpty)
        XCTAssertEqual(calls.count, 7)
    }

    func testCancelledBatchDoesNotStartLibraryReads() async throws {
        let session = try await fixture(providers, challenge, token).link(name: "TV") { _ in }
        let song = ExploreItem(title: "Track", subtitle: "", local: nil, song: GuideSong(artist: "", album: "", recording: "514914c2-19cb-4909-930b-c271b6d672af"))
        let batch = try XCTUnwrap(GuideBatch.choices([song, song]).first)
        let task = Task {
            withUnsafeCurrentTask { $0?.cancel() }
            return try await batch.resolve(session)
        }
        do {
            _ = try await task.value
            XCTFail("Cancelled resolution must not return a queue")
        } catch is CancellationError { }
        XCTAssertEqual(calls.count, 3)
    }

    func testGuidePlaybackUsesExactRecordingAndAlbumEvenOnLaterPage() async throws {
        let session = try await fixture(providers, challenge, token, guideDocument, sameTitle, wrongAlbum, correct, missing)
            .link(name: "TV") { _ in }
        let item = try await BrowseSource(.discover).load(session, layout: HomeLayout()).guides[0].items[1]
        let track = try await session.guideTrack(item)
        XCTAssertEqual(track?.id, "file")
        XCTAssertTrue(calls.last?.url?.query?.contains("album_id=album") == true)
        XCTAssertTrue(calls.last?.url?.query?.contains("after=2") == true)
        let absent = try await session.guideTrack(item)
        XCTAssertNil(absent)
    }

    func testReleasesKeepFirstIdentityAcrossPagesAndBack() async throws {
        let row = #"{"album":{"kind":"album","title":"Release","in_library":true,"local_id":"a"}}"#
        let page = #"{"items":[{"album":{"title":"Release","musicbrainz_id":"12345678-1234-1234-1234-123456789abc","in_library":true,"local_id":"saved"}},\#(row),\#(row)],"next_cursor":"B","total":7}"#
        let session = try await fixture(providers, challenge, token, releases, page, releases, last, page).link(name: "TV") { _ in }
        let start = [GuideCursor("")]
        let first = try await session.artistReleases(pages: start)
        let second = start + [try XCTUnwrap(first.nextPage)]
        let middle = try await session.artistReleases(pages: second)
        XCTAssertEqual(middle.items.compactMap { $0.album?.albumID }, ["a"])
        let third = second + [try XCTUnwrap(middle.nextPage)]
        do { _ = try await session.artistReleases(pages: third); XCTFail() } catch DNError.invalidResponse {}
        let retry = try await session.artistReleases(pages: third)
        XCTAssertTrue(retry.items.isEmpty)
        let back = try await session.artistReleases(pages: second)
        XCTAssertEqual(back.items.compactMap { $0.album?.albumID }, ["a"])
    }

    func testReleaseCursorWithBasePathAndStalePages() async throws {
        let session = try await fixture(providers, challenge, token, releases, last, releases).link(name: "TV") { _ in }
        let first = try await session.artistReleases()
        XCTAssertEqual(first.items.first?.note, "Tour")
        let end = try await session.artistReleases(after: first.cursor)
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/discover/new-releases")
        XCTAssertTrue(calls.last?.url?.query?.contains("A%2B") == true)
        XCTAssertNil(end.cursor)
        XCTAssertEqual(end.items.first?.album?.albumID, "saved")
        do { _ = try await session.artistReleases(after: first.cursor); XCTFail() } catch DNError.invalidResponse {}
    }
}
