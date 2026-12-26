import XCTest
import Foundation
@testable import OtoHariCore

private let group = "bbbbbbbb-1111-2222-3333-444455556666"
private let band = CatalogArtist(id: "aabbaabb-1111-2222-3333-444455556666", name: "Same", detail: "Band", local: nil)!

final class ArtistCatalogClientTests: ClientFixture {
    func testPopularityRanksOwnedRecordingsAcrossPagesAndKeepsUnmatchedSongs() async throws {
        let pin = Pin(.artist, "a", "Band", radioID: band.id)
        let source = BrowseSource(.home, detail: pin, artistSection: .popularity)
        let start = #"{"items":[{"id":"one","artist_name":"Band","album_id":"a","album_title":"Album","title":"Extra"},{"id":"two","artist_name":"Band","album_id":"a","album_title":"Album","title":"Early","recording_mbid":"\#(band.id)"}],"next":"p"}"#
        let chart = #"{"source":"listenbrainz","songs":[{"recording_mbid":"\#(band.id)","listen_count":10},{"recording_mbid":"\#(group.uppercased())","listen_count":23}]}"#
        let end = #"{"items":[{"id":"three","artist_name":"Band","album_id":"a","album_title":"Album","title":"Later","recording_mbid":"\#(group)"},{"id":"four","artist_name":"Band","album_id":"a","album_title":"Album","title":"Copy","recording_mbid":"\#(band.id)"}]}"#
        let api = try fixture(providers, challenge, token, start, chart, end, start, "{}")
        let session = try await api.link(name: "TV") { _ in }
        let ranked = try await source.load(session, layout: HomeLayout())
        XCTAssertEqual(ranked.tracks.map(\.id), ["three", "two", "four", "one"])
        XCTAssertEqual(ranked.listenBrainzCounts, ["two": 10, "three": 23, "four": 10])
        XCTAssertNil(ranked.next)
        XCTAssertTrue(calls.dropLast().last!.url!.absoluteString.contains("source=listenbrainz"))
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("after=p"))
        let fallback = try await source.load(session, layout: HomeLayout())
        XCTAssertTrue(fallback.listenBrainzCounts.isEmpty)
        XCTAssertEqual(fallback.next, "p")
        XCTAssertEqual(fallback.tracks.map(\.id), ["one", "two"])
    }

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
            {"source":"listenbrainz","songs":[{"title":"Local","listen_count":42,"release_group_mbid":"\(group)","track_number":3},
            {"title":"Remote","listen_count":11,"release_group_mbid":"\(group)","disc_number":2,"track_number":3},{"title":"Missing"}]}
            """, """
            {"items":[{"source":"remote","release_group_mbid":"\(group)","disc_number":2,"track_number":3,"track_source_id":"wrong"},
            {"source":"local","release_group_mbid":"\(band.id)","track_number":3,"track_source_id":"other"},
            {"source":"local","release_group_mbid":"\(group)","track_number":3,"track_source_id":"file","duration":42.5,"format":"FLAC"}]}
            """, "cover")
        let session = try await api.link(name: "TV") { _ in }
        let page = try await session.artistPage(band, section: .topSongs)
        XCTAssertEqual(page.entries.map { $0.song?.id }, ["file", nil, nil])
        XCTAssertEqual(page.entries.first?.song?.durationSeconds, 42.5)
        XCTAssertEqual(page.entries.map { $0.listenBrainzCount }, [42, 11, nil])
        let song = try XCTUnwrap(page.entries.first?.song)
        let queue = QueueSnapshot(tracks: [song], index: 0, offsetMs: 2100, repeatMode: 0, next: nil)
        let restored = try XCTUnwrap(QueueSnapshot.decode(try XCTUnwrap(queue.encoded()))?.tracks.first)
        XCTAssertEqual(restored.format, "flac")
        XCTAssertEqual(restored.discNumber, 1)
        XCTAssertEqual(restored.trackNumber, 3)
        XCTAssertEqual(restored.albumId, "")
        XCTAssertEqual(restored.artworkKey, "group:\(group)")
        XCTAssertEqual(CollectionArt([restored]).parts, ["group:\(group)"])
        XCTAssertEqual(calls.last?.httpMethod, "POST")
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertEqual(body?.rows("items").count, 2)
        XCTAssertEqual(body?.rows("items").first?["disc_number"] as? Int, 1)
        let cover = try await session.cover(restored)
        XCTAssertEqual(cover, Data("cover".utf8))
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/covers/release-group/" + group)
        XCTAssertEqual(calls.count, 6)
    }

    func testChartWithAmbiguousFilesLeavesTheSongForPreview() async throws {
        let client = try fixture(providers, challenge, token, """
            {"songs":[{"title":"Two matches","release_group_mbid":"\(group)","track_number":1}]}
            """, """
            {"items":[{"source":"local","release_group_mbid":"\(group)","track_number":1,"track_source_id":"a"},
                      {"source":"local","release_group_mbid":"\(group)","track_number":1,"track_source_id":"b"}]}
            """)
        let session = try await client.link(name: "TV") { _ in }
        let page = try await session.artistPage(band, section: .topSongs)
        let entry = try XCTUnwrap(page.entries.first)
        XCTAssertNil(entry.song)
        XCTAssertEqual(entry.sample.title, "Two matches")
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
        XCTAssertEqual(body?.count, 2)
        XCTAssertEqual(body?["artist_name"] as? String, band.name)
        do { _ = try await session.followStatus(band); XCTFail("Wrong artist") } catch DNError.invalidResponse {}
    }

    func testFollowPreservesArtistNameAndChecksApprovalBeforeUnfollowing() async throws {
        let target = try XCTUnwrap(CatalogArtist(id: band.id, name: "  七 & \"Blue\"  ", detail: "", local: nil))
        let off = #"{"artist_mbid":"\#(band.id)","followed":false,"auto_download":false}"#
        let pending = #"{"artist_mbid":"\#(band.id)","followed":true,"auto_download":true,"auto_download_state":"pending"}"#
        let approved = pending.replacingOccurrences(of: "pending", with: "approved")
        let client = try fixture(providers, challenge, token, off, off, pending, approved, approved, approved, off)
        let session = try await client.link(name: "TV") { _ in }
        let initial = try await session.followStatus(target)
        let result = try await session.toggleFollow(target, previous: initial)
        XCTAssertTrue(result.pendingDownload)
        do { _ = try await session.toggleFollow(target, previous: result); XCTFail("Approval changed") }
        catch DNError.invalidResponse {}
        XCTAssertEqual(calls.dropFirst(3).compactMap(\.httpMethod), ["GET", "GET", "PUT", "GET"])
        let payload = try JSONSerialization.jsonObject(with: XCTUnwrap(calls[5].httpBody)) as? Row
        XCTAssertEqual(payload?["artist_name"] as? String, "七 & \"Blue\"")
        let current = try await session.followStatus(target)
        let removed = try await session.toggleFollow(target, previous: current)
        XCTAssertFalse(removed.followed)
        let removal = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertEqual(removal?.count, 1)
        XCTAssertEqual(removal?["followed"] as? Bool, false)
    }

    func testUnsupportedFollowIsDistinctFromMalformedStatus() async throws {
        let client = try fixture(providers, challenge, token, "missing",
                                 #"{"artist_mbid":"\#(band.id)","followed":1,"auto_download":false}"#)
        let session = try await client.link(name: "TV") { _ in }
        let missing = try await session.availableFollowStatus(band)
        XCTAssertNil(missing)
        do { _ = try await session.availableFollowStatus(band); XCTFail("Numeric follow flag") }
        catch DNError.invalidResponse {}
        XCTAssertEqual(calls.dropFirst(3).compactMap(\.httpMethod), ["GET", "GET"])
    }

    func testChartRetryRejectsMismatchedFinalPageAndKeepsTheRequestedPeriod() async throws {
        let api = try fixture(providers, challenge, token,
            #"{"items":[],"offset":0,"limit":24,"has_more":true}"#,
            #"{"items":[],"offset":0,"has_more":false}"#,
            #"{"items":[],"offset":24,"range_key":"this_month"}"#,
            #"{"items":[],"offset":24,"has_more":1}"#,
            #"{"items":[],"offset":24,"has_more":true,"limit":true}"#,
            #"{"items":[{"title":"Next"}],"range_key":"this_week","offset":24,"has_more":false}"#)
        let session = try await api.link(name: "Phone") { _ in }
        let first = try await session.explore(.popular, period: .week)
        let next = try XCTUnwrap(first.next)
        for _ in 0..<4 {
            do {
                _ = try await session.explore(.popular, period: .week, offset: next)
                XCTFail("Accepted a page with mismatched metadata")
            } catch DNError.invalidResponse {}
        }
        let last = try await session.explore(.popular, period: .week, offset: next)
        XCTAssertEqual(last.items.first?.title, "Next")
        XCTAssertNil(last.next)
        let offsets = calls.suffix(6).compactMap { request in
            request.url.flatMap { URLComponents(url: $0, resolvingAgainstBaseURL: false) }?
                .queryItems?.first { $0.name == "offset" }?.value
        }
        XCTAssertEqual(offsets, ["0", "24", "24", "24", "24", "24"])
    }

    func testExploreScopesChartsAndUsesOnlyVerifiedLocalIDs() async throws {
        let api = try fixture(providers, challenge, token, """
            {"offset":24,"limit":24,"has_more":true,"items":[
            {"title":"Owned","artist_name":"In library","local_id":"a","in_library":true,"listen_count":3},
            {"title":"Remote","artist_name":"Band","local_id":"bad","in_library":false}]}
            """, #"{"items":[{"name":"Local","local_id":"b","in_library":true},{"name":"Other","musicbrainz_id":"\#(band.id)"}]}"#,
            #"{"offset":0,"limit":0,"has_more":true,"items":[]}"#)
        let session = try await api.link(name: "TV") { _ in }
        let top = try await session.explore(.top, period: .year, offset: 24)
        XCTAssertTrue(try XCTUnwrap(calls.last?.url?.absoluteString).contains("range=this_year"))
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/home/your-top/albums")
        XCTAssertEqual(top.next, 48)
        XCTAssertEqual(top.items.first?.subtitle, "In library · 3 plays · In library")
        XCTAssertEqual(top.items.first?.caption(.ja), "In library · 3回再生 · ライブラリ内")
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

    func testArtistProfileExposesLibraryCountsWhilePreservingSummary() async throws {
        let client = try fixture(providers, challenge, token,
            #"{"id":"a","artist_mbid":"\#(band.id)","album_count":4,"track_count":42}"#,
            #"{"country":"GB","tags":["alternative"]}"#,
            #"{"description":"Bio"}"#)
        let session = try await client.link(name: "Phone") { _ in }
        let pin = Pin(.artist, "a", "Radiohead", radioID: band.id)
        let profile = try await session.artistProfile(pin)
        XCTAssertEqual(profile.albumCount, 4)
        XCTAssertEqual(profile.trackCount, 42)
        XCTAssertEqual(profile.summary, "GB · 4 albums · 42 tracks")
        XCTAssertEqual(profile.catalog?.id, band.id)
    }

    func testDiscographyDecodesBucketsYearOwnedPendingAndMergesPages() throws {
        let otherGroup = "cccccccc-1111-2222-3333-444455556666"
        let thirdGroup = "dddddddd-1111-2222-3333-444455556666"
        let page1 = """
        {
          "offset": 0,
          "albums": [
            {"id":"\(group)","title":"OK Computer","year":1997,"in_library":true,"local_album_id":"alb1","requested":false},
            {"id":"\(otherGroup)","title":"In Rainbows","year":2007,"in_library":false,"requested":false}
          ],
          "eps": [
            {"id":"\(thirdGroup)","title":"Airbag / How Am I Driving?","year":1998,"in_library":false,"requested":true}
          ],
          "singles": [],
          "has_more": true,
          "next_offset": 100,
          "warming": false
        }
        """
        let page2 = """
        {
          "offset": 100,
          "albums": [
            {"id":"\(otherGroup)","title":"In Rainbows","year":2007,"in_library":false,"requested":false}
          ],
          "eps": [],
          "singles": [
            {"id":"\(thirdGroup)","title":"Creep","year":1992,"in_library":false,"requested":false}
          ],
          "has_more": false,
          "warming": true
        }
        """
        let first = try ArtistDiscography.decode(data: Data(page1.utf8), artist: band, expectedOffset: 0)
        XCTAssertEqual(first.albums.count, 2)
        XCTAssertTrue(first.albums[0].owned)
        XCTAssertEqual(first.albums[0].albumID, "alb1")
        XCTAssertEqual(first.albums[0].year, "1997")
        XCTAssertFalse(first.albums[1].owned)
        XCTAssertTrue(first.albums[1].sample.requestable)
        XCTAssertFalse(first.albums[1].sample.requested)
        XCTAssertEqual(first.eps.first?.year, "1998")
        XCTAssertTrue(first.eps.first?.sample.requested == true)
        XCTAssertFalse(first.eps.first?.sample.requestable == true)
        XCTAssertEqual(first.nextOffset, 100)

        let second = try ArtistDiscography.decode(data: Data(page2.utf8), artist: band, expectedOffset: 100)
        let merged = first.merging(second)
        XCTAssertEqual(merged.albums.count, 2)
        XCTAssertEqual(merged.eps.count, 1)
        XCTAssertEqual(merged.singles.count, 1)
        XCTAssertNil(merged.nextOffset)
        XCTAssertTrue(merged.warming)
    }

    func testDiscographyDiskCacheIsAccountScopedAndSupportsSilentRefreshAndRequestUpdate() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("discography-cache-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let cache = ArtistDiscographyCache(directory: dir)

        let initialJSON = """
        {
          "offset": 0,
          "albums": [
            {"id":"\(group)","title":"Missing Album","year":2001,"in_library":false,"requested":false}
          ],
          "eps": [],
          "singles": [],
          "has_more": false
        }
        """
        let refreshedJSON = """
        {
          "offset": 0,
          "albums": [
            {"id":"\(group)","title":"Missing Album","year":2001,"in_library":true,"local_album_id":"alb9","requested":false}
          ],
          "eps": [],
          "singles": [],
          "has_more": false
        }
        """
        // Each fixture on this XCTestCase shares the same request log and response cursor.
        let api1 = try fixture(providers, challenge, token, initialJSON, refreshedJSON, "lost-network")
        let session1 = try await api1.link(name: "Phone") { _ in }
        let session2 = DroppedNeedle.LibrarySession(client: api1, token: "other-user", device: "Phone")

        let empty = await session1.cachedDiscography(band, cache: cache)
        XCTAssertNil(empty)

        let fetched = try await session1.fetchDiscography(band, offset: 0, cache: cache)
        XCTAssertEqual(fetched.albums.first?.sample.title, "Missing Album")
        XCTAssertFalse(fetched.albums.first?.owned ?? true)

        let cached = await session1.cachedDiscography(band, cache: cache)
        XCTAssertEqual(cached?.albums.first?.sample.title, "Missing Album")
        XCTAssertTrue(cached?.albums.first?.sample.requestable == true)

        // Separate account must not read session1's cached discography.
        let otherCached = await session2.cachedDiscography(band, cache: cache)
        XCTAssertNil(otherCached)

        // Marking a release requested updates the disk cache immediately.
        await session1.markDiscographyRequested(artist: band, group: group, cache: cache)
        let requestedCached = await session1.cachedDiscography(band, cache: cache)
        XCTAssertEqual(requestedCached?.albums.first?.sample.requested, true)
        XCTAssertEqual(requestedCached?.albums.first?.sample.requestable, false)

        // Silent background refresh replaces the cached data with the latest server state.
        let refreshed = try await session1.fetchDiscography(band, offset: 0, cache: cache)
        XCTAssertEqual(refreshed.albums.first?.owned, true)
        XCTAssertEqual(refreshed.albums.first?.albumID, "alb9")

        // Failed refresh preserves the previously cached data.
        do {
            _ = try await session1.fetchDiscography(band, offset: 0, cache: cache)
            XCTFail("Expected network error")
        } catch {}
        let preserved = await session1.cachedDiscography(band, cache: cache)
        XCTAssertEqual(preserved?.albums.first?.owned, true)

        // Corrupt JSON on disk fails gracefully without throwing.
        await cache.save(data: Data("{not valid".utf8), account: session1.discographyAccountKey, artistID: band.id)
        let corrupt = await session1.cachedDiscography(band, cache: cache)
        XCTAssertNil(corrupt)
    }

    func testArtistLibraryAlbumsReturnsPicksAndReleaseYears() async throws {
        let client = try fixture(providers, challenge, token, """
            {"items":[
                {"id":"alb1","title":"OK Computer","artist_name":"Radiohead","year":1997,"release_group_mbid":"\(group)"},
                {"id":"alb2","title":"Kid A","artist_name":"Radiohead","year":2000}
            ]}
            """)
        let session = try await client.link(name: "Phone") { _ in }
        let pin = Pin(.artist, "a", "Radiohead", radioID: band.id)
        let result = try await session.artistLibraryAlbums(pin)
        XCTAssertEqual(result.page.picks.map(\.pin.title), ["OK Computer", "Kid A"])
        XCTAssertEqual(result.years["alb1"], 1997)
        XCTAssertEqual(result.years["alb2"], 2000)
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/library/artists/a/albums")
    }
}
