import XCTest
import Foundation
@testable import OtoHariCore

private let group = "bbbbbbbb-1111-2222-3333-444455556666"
private let band = CatalogArtist(id: "aabbaabb-1111-2222-3333-444455556666", name: "Same", detail: "Band", local: nil)!

final class ArtistCatalogClientTests: ClientFixture {
    func testHighlightsKeepRankAndLibraryIdentityWithoutReplacingTheFullChart() async throws {
        let chart = """
            {"albums":[{"title":"First","musicbrainz_id":"\(group)","local_id":"foreign","in_library":false},
            {"title":"Duplicate","musicbrainz_id":"\(group)"},{"title":"Local","local_id":"copy","in_library":true},
            {"title":"Only in full chart","musicbrainz_id":"\(band.id)"}]}
            """
        let api = try fixture(providers, challenge, token, chart, chart, #"{"albums":[{"title":"Unknown","local_id":"not-owned"}]}"#)
        let session = try await api.link(name: "TV") { _ in }
        let preview = try await session.artistHighlights(band)
        XCTAssertEqual(preview.map(\.sample.title), ["First", "Local"])
        XCTAssertFalse(try XCTUnwrap(preview.first).owned)
        XCTAssertNil(preview.first?.albumID)
        let pin = try await session.libraryAlbum(XCTUnwrap(preview.last))
        XCTAssertEqual(pin.key, "copy")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/artists/" + band.id + "/top-albums")
        XCTAssertEqual(calls.last?.url?.query, "count=3")
        let chartPage = try await session.artistPage(band, section: .topAlbums)
        XCTAssertEqual(chartPage.entries.count, 4)
        XCTAssertEqual(calls.last?.url?.query, "count=20")
        let unlinked = try await session.artistHighlights(band)
        XCTAssertTrue(unlinked.isEmpty)
    }

    func testCatalogArtistsStayDistinctAndRemoteIDsStayRemote() async throws {
        let api = try fixture(providers, challenge, token, """
            {"artist_status":"partial","albums":[],"tracks":[],"artists":[
            {"kind":"artist","musicbrainz_id":"\(band.id)","title":"Same","id":"remote","disambiguation":"Band","in_library":false},
            {"kind":"artist","musicbrainz_id":"\(band.id)","title":"Duplicate"},
            {"kind":"artist","musicbrainz_id":"\(group)","title":"Same","id":"local","in_library":true},
            {"kind":"artist","musicbrainz_id":"../bad","title":"Other"}]}
            """, #"{"country":"GB","tags":["rock","rock"]}"#, #"{"description":"A band"}"#)
        let session = try await api.link(name: "TV") { _ in }
        let hits = try await session.catalogSearch("Same")
        XCTAssertTrue(hits.incomplete)
        XCTAssertEqual(hits.artists.map(\.id), [band.id, group])
        XCTAssertNil(hits.artists.first?.local)
        XCTAssertEqual(hits.artists.last?.local?.key, "local")
        let profile = try await session.catalogProfile(XCTUnwrap(hits.artists.first))
        XCTAssertEqual(profile.summary, "Band · GB")
        XCTAssertEqual(profile.biography, "A band")
        XCTAssertEqual(profile.radio?.key, "artist:" + band.id)
        XCTAssertEqual(CollectionArt.path("artist:" + band.id), "covers/artist/" + band.id)
        XCTAssertNil(CollectionArt.path("artist:bad"))
    }

    func testSparseDiscographyAndLibraryAlbumUseSeparateIDs() async throws {
        let api = try fixture(providers, challenge, token, #"{"eps":[],"has_more":true,"next_offset":100}"#,
            #"{"offset":100,"eps":[{"id":"\#(group)","title":"Live","in_library":true}],"has_more":false}"#,
            #"{"items":[{"album_id":"local","release_group_mbid":"\#(group)"}]}"#,
            #"{"items":[{"album_id":"wrong","release_group_mbid":"\#(band.id)"}]}"#)
        let session = try await api.link(name: "TV") { _ in }
        let page = try await session.artistPage(band, section: .eps)
        let entry = try XCTUnwrap(page.entries.first)
        let url = try XCTUnwrap(calls.last?.url?.absoluteString)
        XCTAssertTrue(url.contains("offset=100") && url.contains("limit=100"))
        let album = try await session.libraryAlbum(entry)
        XCTAssertEqual(album.key, "local")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/library/albums/match/" + group)
        do { _ = try await session.libraryAlbum(entry); XCTFail("Wrong group") } catch DNError.invalidResponse {}
    }

    func testSparseFetchIsBoundedAndRejectsStuckCursor() async throws {
        func page(_ next: Int) -> String { #"{"singles":[],"has_more":true,"next_offset":\#(next)}"# }
        let api = try fixture(providers, challenge, token, page(1), page(2), page(3), page(4), page(5), page(6), page(6))
        let session = try await api.link(name: "TV") { _ in }
        let result = try await session.artistPage(band, section: .singles)
        XCTAssertEqual(result.next, 5)
        XCTAssertEqual(calls.count, 8)
        do { _ = try await session.artistPage(band, section: .singles, offset: 5); XCTFail("Loop") } catch DNError.invalidResponse {}
    }

    func testChartUsesOnlyLocalFilesMatchingExactPositions() async throws {
        let api = try fixture(providers, challenge, token, """
            {"songs":[{"title":"Local","release_group_mbid":"\(group)","track_number":3},
            {"title":"Remote","release_group_mbid":"\(group)","disc_number":2,"track_number":3},{"title":"Missing"}]}
            """, """
            {"items":[{"source":"remote","release_group_mbid":"\(group)","disc_number":2,"track_number":3,"track_source_id":"wrong"},
            {"source":"local","release_group_mbid":"\(band.id)","track_number":3,"track_source_id":"other"},
            {"source":"local","release_group_mbid":"\(group)","track_number":3,"track_source_id":"file","duration":42.5}]}
            """)
        let session = try await api.link(name: "TV") { _ in }
        let page = try await session.artistPage(band, section: .topSongs)
        XCTAssertEqual(page.entries.map { $0.song?.id }, ["file", nil, nil])
        XCTAssertEqual(page.entries.first?.song?.durationSeconds, 42.5)
        XCTAssertEqual(calls.last?.httpMethod, "POST")
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertEqual(body?.rows("items").count, 2)
        XCTAssertEqual(body?.rows("items").first?["disc_number"] as? Int, 1)
    }

    func testPartialChartsPreservePreviews() async throws {
        let api = try fixture(providers, challenge, token, #"{"albums":[],"needs_account":["listenbrainz"]}"#,
            #"{"songs":[{"title":"Song","release_group_mbid":"\#(group)","track_number":1}]}"#, "missing")
        let session = try await api.link(name: "TV") { _ in }
        let albums = try await session.artistPage(band, section: .topAlbums)
        XCTAssertTrue(albums.notice.contains("account"))
        let songs = try await session.artistPage(band, section: .topSongs)
        XCTAssertEqual(songs.entries.first?.sample.title, "Song")
        XCTAssertFalse(try XCTUnwrap(songs.entries.first).owned)
        XCTAssertTrue(songs.notice.contains("Previews"))
    }

    func testFollowChecksIdentityAndStaleAccountBeforeWriting() async throws {
        let before = #"{"artist_mbid":"\#(band.id)","followed":false,"auto_download":false}"#
        let after = #"{"artist_mbid":"\#(band.id)","followed":true,"auto_download":false}"#
        let api = try fixture(providers, challenge, token, before, after, before, after, after.replacingOccurrences(of: band.id, with: group))
        let session = try await api.link(name: "TV") { _ in }
        let initial = try await session.followStatus(band)
        do { _ = try await session.toggleFollow(band, previous: initial); XCTFail("Stale") } catch DNError.invalidResponse {}
        XCTAssertTrue(calls.suffix(2).allSatisfy { $0.httpMethod == "GET" })
        let updated = try await session.toggleFollow(band, previous: initial)
        XCTAssertTrue(updated.followed)
        XCTAssertEqual(calls.last?.httpMethod, "PUT")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/artists/" + band.id + "/follow")
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertEqual(body?["followed"] as? Bool, true)
        do { _ = try await session.followStatus(band); XCTFail("Wrong artist") } catch DNError.invalidResponse {}
    }

    func testExploreScopesChartsAndUsesOnlyVerifiedLocalIDs() async throws {
        let api = try fixture(providers, challenge, token, """
            {"offset":24,"limit":24,"has_more":true,"items":[
            {"title":"Owned","artist_name":"Band","local_id":"a","in_library":true,"listen_count":3},
            {"title":"Remote","artist_name":"Band","local_id":"bad","in_library":false}]}
            """, #"{"items":[{"name":"Local","local_id":"b","in_library":true},{"name":"Other","musicbrainz_id":"\#(band.id)"}]}"#,
            #"{"offset":0,"limit":0,"has_more":true,"items":[]}"#)
        let session = try await api.link(name: "TV") { _ in }
        let top = try await session.explore(.top, period: .year, offset: 24)
        XCTAssertTrue(try XCTUnwrap(calls.last?.url?.absoluteString).contains("range=this_year"))
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/home/your-top/albums")
        XCTAssertEqual(top.next, 48)
        let album = try await session.libraryAlbum(XCTUnwrap(top.items.first?.album))
        XCTAssertEqual(album.key, "a")
        XCTAssertFalse(try XCTUnwrap(top.items.last?.album).owned)
        let trending = try await session.explore(.trending).items
        XCTAssertEqual(trending.first?.local?.key, "b")
        XCTAssertEqual(trending.last?.artist?.id, band.id)
        do { _ = try await session.explore(.popular); XCTFail("Stuck chart") } catch DNError.invalidResponse {}
    }

    func testConcertSourcesSurvivePreviewWithoutOpeningListingURLs() async throws {
        let api = try fixture(providers, challenge, token, """
            {"items":[
                {"source":"jambase","artist_name":"Band","artist_mbid":"\(band.id)","event_name":"Tour","local_date":"2027-02-10",
                 "status":"rescheduled","ticket_url":"https://outside.example/"},
                {"source":"ticketmaster","artist_name":"Band"},
                {"source":"skiddle","artist_name":"Band"},
                {"source":"unknown","artist_name":"Band"},
                {"artist_name":"Band"}]}
            """)
        let session = try await api.link(name: "TV") { _ in }
        let cards = try await session.discoveryPreview(.concerts).cards
        XCTAssertEqual(cards.map(\.subtitle), ["JamBase · Rescheduled · Band · 2027-02-10",
            "Ticketmaster · Band", "Skiddle · Band", "Band", "Band"])
        XCTAssertEqual(cards.first?.guide?.items.first?.artist?.id, band.id)
        XCTAssertTrue(calls.allSatisfy { $0.url?.host == "music.example" })
    }

    func testConcertCreditFollowsSourceAndDistanceUsesSavedCity() async throws {
        let api = try fixture(providers, challenge, token, """
            {"items":[
                {"artist_name":"Band","source":"skiddle","city":"Kyoto","distance_km":0.5,"matched_city":"Kyoto"},
                {"artist_name":"Live","source":"jambase","city":"Oakland","region":"CA","country_code":"US",
                 "distance_km":12.4,"matched_city":"San Francisco","ticket_url":"https://outside.example/"}
            ]}
            """, #"{"items":[{"artist_name":"JamBase","matched_city":"Osaka","distance_km":true}]}"#)
        let session = try await api.link(name: "TV") { _ in }
        let mixed = try await session.explore(.concerts)
        XCTAssertTrue(mixed.hasJamBase)
        XCTAssertEqual(mixed.items.map(\.subtitle), ["Skiddle · Band · Kyoto · <1 km",
            "JamBase · Live · Oakland · CA · US · 12.4 km from San Francisco"])
        let older = try await session.explore(.concerts)
        XCTAssertFalse(older.hasJamBase)
        XCTAssertEqual(older.items.first?.subtitle, "JamBase · Osaka")
        XCTAssertTrue(calls.allSatisfy { $0.url?.host == "music.example" })
    }

    func testFollowingReleasesAndConcertsStayOnDN() async throws {
        let api = try fixture(providers, challenge, token, #"{"artists":[{"artist_mbid":"\#(band.id)","name":"Band"}]}"#,
            #"{"items":[{"release_group_mbid":"\#(group)","artist_mbid":"\#(band.id)","artist_name":"Band","title":"Live","in_library":true}]}"#,
            """
            {"configured":true,"items":[{"artist_mbid":"\(band.id)","artist_name":"Band","event_name":"Tour","status":"cancelled",
                "matched_city":"Tokyo","ticket_url":"https://example.org/"}]}
            """, #"{"configured":false,"items":[]}"#)
        let session = try await api.link(name: "TV") { _ in }
        let followed = try await session.explore(.following)
        XCTAssertEqual(followed.items.first?.artist?.id, band.id)
        let releases = try await session.explore(.releases)
        XCTAssertEqual(releases.items.first?.tile, "group:" + group)
        XCTAssertTrue(try XCTUnwrap(calls.last?.url?.absoluteString).contains("include_owned=true"))
        let concerts = try await session.explore(.concerts)
        XCTAssertEqual(concerts.items.first?.artist?.id, band.id)
        XCTAssertEqual(concerts.items.first?.subtitle, "Cancelled · Band · Tokyo")
        let empty = try await session.explore(.concerts)
        XCTAssertTrue(empty.notice.contains("configured"))
        XCTAssertTrue(calls.allSatisfy { $0.url?.host == "music.example" })
    }
}
