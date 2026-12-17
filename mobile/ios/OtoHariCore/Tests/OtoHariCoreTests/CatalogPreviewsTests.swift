import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class CatalogPreviewsClientTests: ClientFixture {
    func testWeeklyActionsLocalizeWithoutChangingNavigationKeys() {
        for language in AppLanguage.allCases {
            XCTAssertEqual(Set(WeeklyTab.allCases.map { language[$0.title] }).count, WeeklyTab.allCases.count)
            for tab in WeeklyTab.allCases { XCTAssertEqual(AppLanguage.en[tab.title], tab.rawValue) }
            XCTAssertNotEqual(language[.resumeQueue], language[.play])
            XCTAssertNotEqual(language[.sampleMissing], language[.sampleFailed])
        }
        XCTAssertEqual(AppLanguage.ja[WeeklyTab.week.title], "今週")
        XCTAssertEqual(AppLanguage.de[.resumeQueue], "Warteschlange fortsetzen")
    }

    func testDailyMixPreviewKeepsTheDisplayedRecordingWhenTheSlotChanges() async throws {
        let board = """
        {"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[{"id":"slot","name":"Morning","tracks":[
            {"title":"Same","artist_name":"Guest","local_track_id":"take1","reason":{"line":"ignore"}},
            {"title":"Same","artist_name":"Guest","kind":"new","reason":{"line":"Near Sunset"}},
            {"title":"Same","artist_name":"Guest","local_track_id":"take2","album":{"title":"Live"}}]}]}}]}
        """
        let client = try DroppedNeedle(address: server, clientID: "otohari-tv", fetch: { request, _ in
            self.calls.append(request)
            switch self.calls.count {
            case 1: return Reply(status: 200, data: Data(board.utf8))
            case 2: return Reply(status: 200, data: Data(board.replacingOccurrences(of: "take2", with: "take3").utf8))
            case 3: return Reply(status: 206, data: Data([1, 2]), type: "audio/wav")
            default: return Reply(status: 200, data: Data("{}".utf8))
            }
        }, now: { 0 }, wait: { _ in })
        let session = DroppedNeedle.LibrarySession(client: client, token: "test", device: "TV")
        let other = DroppedNeedle.LibrarySession(client: client, token: "other", device: "TV")
        let rows = try await session.discover()
        let mix = try XCTUnwrap(rows.first?.mix)
        XCTAssertEqual(mix.entries.map(\.queueIndex), [0, nil, 1])
        XCTAssertEqual(mix.entries.map(\.reason), [nil, "Near Sunset", nil])
        XCTAssertEqual(mix.summary(.ja), "ライブラリ内2曲 · 新規1曲")
        XCTAssertEqual(mix.entries[1].subtitle(.ja), "新規 · Guest")
        let updated = try await session.discover()
        XCTAssertEqual(updated.first?.tracks.last?.id, "take3")
        let sample = try XCTUnwrap(mix.entries.last?.sample)
        do { _ = try await other.previews(sample); XCTFail("Stale session") } catch DNError.invalidResponse {}
        let clips = try await session.previews(sample)
        let audio = try await session.previewBytes(XCTUnwrap(clips.first))
        XCTAssertEqual(audio, Data([1, 2]))
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/stream/local/take2")
        XCTAssertEqual(calls.last?.value(forHTTPHeaderField: "Range"), "bytes=0-2097151")
        let external = try await session.previews(XCTUnwrap(mix.entries[1].sample))
        XCTAssertTrue(external.isEmpty)
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/discover/track-preview")
        XCTAssertEqual(calls.count, 4)
    }

    func testSuggestionUsesOnlyTheExactTrackAndOriginalOnlineSession() async throws {
        let client = try DroppedNeedle(address: server, clientID: "otohari-tv", fetch: { request, limit in
            self.calls.append(request)
            XCTAssertEqual(limit, 2_097_152)
            return Reply(status: self.calls.count == 1 ? 200 : 206, data: Data([1, 2]), type: "audio/wav")
        }, now: { 0 }, wait: { _ in })
        let session = DroppedNeedle.LibrarySession(client: client, token: "test", device: "TV")
        let other = DroppedNeedle.LibrarySession(client: client, token: "other", device: "TV")
        let item = session.suggestionPreview(Track(id: "song02", title: "Version", artistName: "Guest", albumId: "record", albumTitle: "Live"))
        let clips = try await session.previews(item)
        XCTAssertEqual(clips.map(\.title), ["Version"])
        let clip = try XCTUnwrap(clips.first)
        do { _ = try await other.previews(item); XCTFail("Stale session") } catch DNError.invalidResponse {}
        session.policy.offlineOnly = true
        do { _ = try await session.previews(item); XCTFail("Offline") } catch DNError.invalidResponse {}
        do { _ = try await session.previewBytes(clip); XCTFail("Offline") } catch DNError.invalidResponse {}
        XCTAssertTrue(calls.isEmpty)
        session.policy.offlineOnly = false
        do { _ = try await session.previewBytes(clip); XCTFail("Range ignored") } catch DNError.invalidResponse {}
        let audio = try await session.previewBytes(clip)
        XCTAssertEqual(audio, Data([1, 2]))
        XCTAssertEqual(calls.count, 2)
        XCTAssertEqual(calls.first?.url, calls.last?.url)
        XCTAssertEqual(calls.first?.url?.path, "/dn/api/v3/stream/local/song02")
        XCTAssertEqual(calls.first?.value(forHTTPHeaderField: "Range"), "bytes=0-2097151")
    }

    func testCategoryPagesUseRawOffsetAndRejectStaleReplies() async throws {
        let local = #"{"kind":"track","in_library":true,"id":"song01","title":"Live","artist":"River","track":{"album_id":"album01","album_title":"Disc","duration_seconds":162}}"#
        let preview = #"{"kind":"track","in_library":false,"title":"Unreleased","artist":"River"}"#
        let rows = (Array(repeating: local, count: 23) + [preview]).joined(separator: ",")
        let first = #"{"bucket":"tracks","offset":0,"limit":24,"status":"partial","results":[\#(rows)]}"#
        let client = try fixture(first, #"{"bucket":"tracks","offset":0,"limit":24,"results":[]}"#, #"{"bucket":"tracks","offset":24,"limit":24,"status":"ok","results":[]}"#, #"{"bucket":"artists","offset":0,"limit":24,"status":"ok","results":[{"kind":"artist","title":"No catalog ID","id":"artist01","in_library":true},{"kind":"artist","title":"Band","id":"artist02","in_library":true,"musicbrainz_id":"11111111-1111-4111-8111-111111111111"}]}"#, #"{"bucket":"albums","offset":0,"limit":24,"status":"ok","results":[{"kind":"album","title":"Local","artist":"Band","id":"album01","in_library":true},{"kind":"album","title":"Preview","artist":"Band","in_library":false}]}"#)
        let session = DroppedNeedle.LibrarySession(client: client, token: "test", device: "TV")
        let page = CatalogPage(.tracks)
        let result = try await session.catalogSearch(" R+B ", page: page)
        XCTAssertTrue(result.incomplete)
        XCTAssertEqual(result.local.map(\.id), ["song01"])
        XCTAssertEqual(result.local.first?.durationSeconds, 162)
        XCTAssertEqual(result.items.map(\.title), ["Unreleased"])
        let next = try XCTUnwrap(result.next)
        XCTAssertEqual(next.offset, 24)
        XCTAssertEqual(next.previous, page)
        XCTAssertEqual(next.number, 2)
        do {
            _ = try await session.catalogSearch("R+B", page: next)
            XCTFail("Stale page")
        } catch DNError.invalidResponse {}
        let last = try await session.catalogSearch("R+B", page: next)
        XCTAssertEqual(last.page, next)
        XCTAssertNil(last.next)
        let request = try XCTUnwrap(calls.last?.url)
        XCTAssertEqual(request.path, "/dn/api/v3/search/tracks")
        let params = URLComponents(url: request, resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertEqual(params?.first { $0.name == "offset" }?.value, "24")
        XCTAssertEqual(params?.first { $0.name == "q" }?.value, "R+B")
        let artists = try await session.catalogSearch("River", page: CatalogPage(.artists))
        XCTAssertEqual(artists.collections.map(\.key), ["artist01"])
        XCTAssertEqual(artists.artists.first?.local?.key, "artist02")
        let albums = try await session.catalogSearch("River", page: CatalogPage(.albums))
        XCTAssertEqual(albums.collections.map(\.key), ["album01"])
        XCTAssertEqual(albums.items.map(\.title), ["Preview"])
        do {
            _ = try await session.catalogSearch("https://song.link/i/7", page: page)
            XCTFail("Shared link should never reach a category endpoint")
        } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 5)
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
    }

    func testExplicitCatalogSearchKeepsExternalRowsSeparateAndEscapesAllPreviewFields() async throws {
        let api = try fixture(providers, challenge, token, """
            {"albums":[{"kind":"album","title":"A+B & C","artist":"R+B","in_library":false,"requested":true},
            {"kind":"album","title":"Local","artist":"Band","in_library":true},{"kind":"album","title":"Unknown","artist":"Band"}],
            "tracks":[{"kind":"track","title":"Song?","artist":"R+B","in_library":false,"remote_track":{"album_title":"Disc"}}],
            "album_status":"ok","track_status":"partial"}
            """, """
            {"tracks":[{"title":"One","preview_url":"https://p.dzcdn.net/a"},
             {"title":"Repeat","preview_url":"https://p.dzcdn.net/a"},
             {"title":"Two","preview_url":"https://audio-ssl.itunes.apple.com/b"}]}
            """, #"{"preview_url":"https://s.mzstatic.com/c"}"#)
        let session = try await api.link(name: "TV") { _ in }
        let empty = try await session.catalogSearch(" ")
        XCTAssertTrue(empty.items.isEmpty)
        let hits = try await session.catalogSearch("  R+B  ")
        XCTAssertTrue(hits.incomplete)
        XCTAssertEqual(hits.items.map(\.title), ["A+B & C", "Song?"])
        XCTAssertEqual(hits.items.first?.requested, true)
        XCTAssertEqual(hits.items.last?.context, "Disc")
        XCTAssertTrue(calls[3].url!.absoluteString.contains("scope=all"))
        XCTAssertTrue(calls[3].url!.absoluteString.contains("q=R%2BB"))
        let clips = try await session.previews(XCTUnwrap(hits.items.first))
        XCTAssertEqual(clips.map(\.title), ["One", "Two"])
        let songs = try await session.previews(XCTUnwrap(hits.items.last))
        let song = try XCTUnwrap(songs.first)
        XCTAssertEqual(song.title, "Song?")
        XCTAssertTrue(calls[4].url!.absoluteString.contains("artist=R%2BB"))
        XCTAssertTrue(calls[4].url!.absoluteString.contains("album=A%2BB%20%26%20C"))
        XCTAssertEqual(calls[5].url?.path, "/dn/api/v3/discover/track-preview")
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.value(forHTTPHeaderField: "Authorization") == "Bearer test" })
        let audio = try await song.load { request, limit in
            XCTAssertEqual(limit, 2_097_152)
            XCTAssertEqual(request.url?.host, "s.mzstatic.com")
            XCTAssertFalse(request.httpShouldHandleCookies)
            for header in ["Authorization", "Cookie", "Referer"] { XCTAssertNil(request.value(forHTTPHeaderField: header)) }
            return Reply(status: 206, data: Data([1,2]), type: "audio/mp4; charset=binary")
        }
        XCTAssertEqual(audio, Data([1,2]))
    }

    func testRejectUnapprovedProvidersAndInvalidResponsesBeforePlayback() async throws {
        for address in ["http://a.dzcdn.net/1", "https://a.dzcdn.net.other.example/1", "https://foo@a.mzstatic.com/1",
                        "https://a.mzstatic.com:8443/1", "https://unlisted.example/audio", "file:///tmp/audio"] {
            let clip = PreviewClip(title: "Song", artist: "Artist", address: address)
            do {
                _ = try await clip.load { _, _ in XCTFail("Unexpected download"); throw DNError.denied }
                XCTFail()
            } catch DNError.invalidResponse {}
        }
        let clip = PreviewClip(title: "Song", artist: "Artist", address: "https://a.dzcdn.net/song")
        for response in [Reply(status: 302, data: Data([1]), type: "audio/mp4"), Reply(status: 200, data: Data(), type: "audio/mpeg"),
                         Reply(status: 200, data: Data([1]), type: "text/html"),
                         Reply(status: 200, data: Data(count: 2_097_153), type: "application/octet-stream")] {
            do { _ = try await clip.load { _, _ in response }; XCTFail() } catch DNError.invalidResponse {}
        }
    }

    func testAlbumSamplesKeepServerOrderAndOnlyUseValidPositionsAndRoles() async throws {
        let rows = (1...10).map { n -> String in
            let position = n == 1 ? "7" : n == 2 ? "false" : "-1"
            let role = n <= 3 ? ["best_known", "opener", "deep_cut"][n - 1] : "other"
            return #"{"title":"Song \#(n)","artist_name":"Guest","position":\#(position),"role":"\#(role)","preview_url":"https://p.dzcdn.net/\#(n)"}"#
        }.joined(separator: ",")
        let api = try fixture(#"{"tracks":[\#(rows)]}"#)
        let session = DroppedNeedle.LibrarySession(client: api, token: "test", device: "TV")
        let clips = try await session.previews(CatalogItem(kind: .album, title: "Album", artist: "Band", context: "", requested: false))
        let url = try XCTUnwrap(calls.first?.url?.absoluteString)
        XCTAssertTrue(url.contains("count=8"))
        XCTAssertFalse(url.contains("mode="))
        XCTAssertEqual(clips.count, 8)
        guard clips.count == 8 else { return }
        XCTAssertEqual(clips[0].rowTitle(0), "7 · Song 1")
        XCTAssertEqual(clips[0].artist, "Guest")
        XCTAssertEqual(clips[1].rowTitle(1), "2 · Song 2")
        XCTAssertNil(clips[2].position)
        XCTAssertEqual(clips.prefix(4).map { clip in clip.role.map { AppLanguage.en[$0] } }, ["Best known", "Opener", "Deep cut", nil])
    }

    func testWeeklySamplesRetryAnUnsupportedModeOnly() async throws {
        let api = try fixture(#"{"error":"bad query"}"#, #"{"tracks":[{"title":"Old","preview_url":"https://p.dzcdn.net/old"}]}"#, "guest-forbidden")
        let session = DroppedNeedle.LibrarySession(client: api, token: "test", device: "TV")
        let item = CatalogItem(kind: .album, title: "Album", artist: "A+B", context: "", requested: false, highlights: true)
        let samples = try await session.previews(item)
        XCTAssertEqual(samples.first?.title, "Old")
        XCTAssertTrue(calls[0].url!.absoluteString.contains("mode=audition"))
        XCTAssertEqual(calls[0].url!.absoluteString.replacingOccurrences(of: "&mode=audition", with: ""), calls[1].url!.absoluteString)
        XCTAssertTrue(calls[1].url!.absoluteString.contains("artist=A%2BB"))
        do {
            _ = try await session.previews(item)
            XCTFail("Expected a failure")
        } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 3)
    }

    func testArrivedSamplesResolveByGroupOnDemandAndRejectAnUnrelatedMatch() async throws {
        let group = "11111111-1111-4111-8111-111111111111"
        let api = try fixture("""
            {"status":"ready","set":{"picks":[{"state":"arrived","album":{"title":"Mine","artist_name":"Artist",
              "in_library":true,"musicbrainz_id":"\(group)"}}]}}
            """, #"{"items":[{"album_id":"owned","release_group_mbid":"\#(group)"}]}"#,
            #"{"items":[{"id":"song","title":"Two","artist_name":"Guest","album_id":"owned","album_title":"Mine"}]}"#,
            #"{"items":[{"album_id":"other","release_group_mbid":"22222222-2222-4222-8222-222222222222"}]}"#)
        let session = DroppedNeedle.LibrarySession(client: api, token: "test", device: "TV")
        let week = try await session.weekly(.week)
        let pick = try XCTUnwrap(week.albums.first)
        XCTAssertNil(pick.sampleItem)
        let sample = try XCTUnwrap(pick.expandedSample)
        XCTAssertEqual(calls.count, 1)
        let clips = try await session.previews(sample)
        XCTAssertEqual(clips.first?.title, "Two")
        XCTAssertEqual(calls[1].url?.path, "/dn/api/v3/library/albums/match/" + group)
        XCTAssertTrue(calls[2].url!.absoluteString.contains("album_id=owned"))
        let row = ExploreItem(["title": "Mine", "artist_name": "Artist", "in_library": true, "musicbrainz_id": group],
                              section: .popular, origin: .deck)
        let deck = try XCTUnwrap(row?.libraryPreview)
        do { _ = try await session.previews(deck); XCTFail("Wrong group") } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 4)
        XCTAssertEqual(calls[1].url, calls.last?.url)
    }

    func testExpandedWeeklyPickPlaysOnlyBoundedAudioFromThisLibrary() async throws {
        let picks = #"{"status":"ready","set":{"picks":[{"album":{"title":"Mine","artist_name":"Artist","in_library":true,"local_id":"owned"}}]}}"#
        let page = """
            {"items":[{"id":"second","title":"Two","artist_name":"Guest","album_id":"owned","album_title":"Mine","track_number":2},
            {"id":"fourth","title":"Four","artist_name":"Artist","album_id":"owned","album_title":"Mine","track_number":4}]}
            """
        let api = try DroppedNeedle(address: server, clientID: "otohari-tv", fetch: { call, limit in
            self.calls.append(call)
            switch self.calls.count {
            case 1: return Reply(status: 200, data: Data(picks.utf8))
            case 2: return Reply(status: 200, data: Data(page.utf8))
            case 3, 4:
                XCTAssertEqual(limit, 2_097_152)
                return Reply(status: self.calls.count == 3 ? 206 : 200, data: Data([1, 2]), type: "audio/wav")
            case 5: return Reply(status: 200, data: Data(page.replacingOccurrences(of: "owned", with: "other").utf8))
            case 6: return Reply(status: 200, data: Data(#"{"items":[]}"#.utf8))
            default: throw DNError.invalidResponse
            }
        }, now: { 0 }, wait: { _ in })
        let session = DroppedNeedle.LibrarySession(client: api, token: "test", device: "TV")
        let week = try await session.weekly(.week)
        let pick = try XCTUnwrap(week.albums.first)
        XCTAssertNil(pick.sampleItem)
        let item = try XCTUnwrap(pick.expandedSample)
        let clips = try await session.previews(item)
        XCTAssertEqual(clips.enumerated().map { $0.element.rowTitle($0.offset) }, ["2 · Two", "4 · Four"])
        XCTAssertEqual(clips.first?.artist, "Guest")
        let list = try XCTUnwrap(calls.last?.url)
        XCTAssertEqual(list.path, "/dn/api/v3/library/tracks")
        let params = try XCTUnwrap(URLComponents(url: list, resolvingAgainstBaseURL: false)?.queryItems)
        XCTAssertTrue(params.contains(.init(name: "album_id", value: "owned")))
        XCTAssertTrue(params.contains(.init(name: "sort", value: "album")))
        XCTAssertTrue(params.contains(.init(name: "limit", value: "8")))
        let other = DroppedNeedle.LibrarySession(client: api, token: "other", device: "TV")
        let last = try XCTUnwrap(clips.last)
        do { _ = try await other.previewBytes(last); XCTFail("Stale session") } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 2)
        let audio = try await session.previewBytes(last)
        XCTAssertEqual(audio, Data([1, 2]))
        let call = try XCTUnwrap(calls.last)
        XCTAssertEqual(call.url?.path, "/dn/api/v3/stream/local/fourth")
        XCTAssertEqual(call.value(forHTTPHeaderField: "Range"), "bytes=0-2097151")
        XCTAssertEqual(call.value(forHTTPHeaderField: "Authorization"), "Bearer test")
        do { _ = try await session.previewBytes(last); XCTFail("Range ignored") } catch DNError.invalidResponse {}
        do { _ = try await session.previews(item); XCTFail("Unrelated album") } catch DNError.invalidResponse {}
        let empty = try await session.previews(item)
        XCTAssertTrue(empty.isEmpty)
        XCTAssertEqual(calls.count, 6)
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" && $0.url?.host == "music.example" })
    }

    func testDiscoverObservationOnlyTargetsGroupAndNeverScrobbles() async throws {
        let group = "11111111-1111-4111-8111-111111111111"
        let api = try fixture(providers, challenge, token, """
            {"status":"ready","set":{"picks":[
            {"album":{"title":"New","artist_name":"Artist","musicbrainz_id":"\(group)","in_library":false}},
            {"album":{"title":"Mine","artist_name":"Artist","in_library":true,"local_id":"album"}}]}}
            """, #"{"tracks":null}"#, "logout")
        let session = try await api.link(name: "TV") { _ in }
        let week = try await session.weekly(.week)
        XCTAssertNil(week.albums.last?.sampleItem)
        let album = try XCTUnwrap(week.albums.first)
        let clips = try await session.previews(XCTUnwrap(album.sampleItem))
        XCTAssertTrue(clips.isEmpty)
        XCTAssertEqual(calls.count, 5)
        XCTAssertTrue(calls[4].url!.absoluteString.contains("mode=audition"))
        try await session.reportSample(album)
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/discover/picks/events")
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertEqual(body?["release_group_mbid"] as? String, group)
        XCTAssertEqual(body?["event"] as? String, "sampled")
    }
}
