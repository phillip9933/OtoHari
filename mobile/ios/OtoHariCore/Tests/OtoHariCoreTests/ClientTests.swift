import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore
@testable import OtoHariHome
@testable import OtoHariPlayback

/// Keep the fixture test-free. XCTest discovery builds one expression per suite,
/// so feature files use separate subclasses instead of one growing extension.
class ClientFixture: XCTestCase {
    let server = "https://music.example/dn"
    let providers = #"{"device_authorization":true}"#
    let challenge = """
    {"user_code":"ABC-234","device_code":"private","expires_in":60,"interval":2,
     "verification_uri":"https://music.example/dn/connect/device",
     "verification_uri_complete":"https://music.example/dn/connect/device#code=ABC-234"}
    """

    let token = #"{"credential_kind":"device_session","token_type":"Bearer","access_token":"test"}"#
    var calls = [URLRequest]()
    var delays = [UInt64]()

    func fixture(_ responses: String...) throws -> DroppedNeedle {
        var clock: TimeInterval = 0
        return try DroppedNeedle(address: server, clientID: "otohari-tv", fetch: { request, _ in
            guard self.calls.count < responses.count else { throw DNError.invalidResponse }
            let body = responses[self.calls.count]
            self.calls.append(request)
            if body == "lost-network" { throw URLError(.networkConnectionLost) }
            if body == "untrusted" { throw URLError(.serverCertificateUntrusted) }
            if body == "guest-forbidden" { return Reply(status: 403, data: Data()) }
            if body == "conflict" { return Reply(status: 409, data: Data()) }
            if request.url?.path.hasSuffix("/listening-history/import") == true { return Reply(status: 202, data: Data(body.utf8)) }
            if body == "throttle" { return Reply(status: 429, data: Data()) }
            if body == "expired-session" { throw DNError.signedOut }
            let status = body == "missing" ? 404 : body == "logout" ? 204 : body.contains("\"error\"") ? 400 : request.url?.path.hasSuffix("/requests/albums") == true ? 202 : 200
            return Reply(status: status, data: Data(body.utf8))
        }, now: { clock }, wait: { self.delays.append($0); clock += Double($0) })
    }
}

final class ClientTests: ClientFixture {
    func testPlaylistDestinationsUseStableIDAndFallbackToAlphabeticalOrder() {
        let choices = [Pin(.playlist, "z", "Zoo"), Pin(.playlist, "m", "Mix"), Pin(.playlist, "a", "April")]
        XCTAssertEqual(choices.playlistDestinations(recent: "m").map { $0.key }, ["m", "a", "z"])
        XCTAssertEqual(choices.playlistDestinations(recent: "removed").map { $0.key }, ["a", "m", "z"])
        XCTAssertEqual(choices.playlistDestinations(recent: nil).map { $0.key }, ["a", "m", "z"])
    }

    func testPlaylistLibrarySeparatesSameIdsAndRecoversPartialReads() async throws {
        let id = "11111111-1111-4111-8111-111111111111"
        let local = DeviceList(id: try XCTUnwrap(UUID(uuidString: id)), title: "Stars", rules: SmartRules(extras: [.genre: "Pop"]))
        let layout = HomeLayout(smart: [local])
        let saved = #"{"playlists":[{"id":"g","name":"Weekly","kind":"weekly_mix"},{"id":"\#(id)","name":"Stars"}]}"#
        let account = #"[{"id":"\#(id)","name":"Stars","min_rating":4,"cover_urls":["/api/v3/library/albums/a/artwork","https://elsewhere.invalid"]}]"#
        let session = try await fixture(providers, challenge, token, saved, account, saved, "missing", "conflict", account,
                                        saved, "conflict", "conflict", "conflict", saved, "expired-session")
            .link(name: "Phone") { _ in }
        func load(_ query: String = "") async throws -> BrowsePage {
            try await BrowseSource(.playlists, query: query).load(session, layout: layout, includeSmartPlaylists: true)
        }
        let all = try await load()
        XCTAssertFalse(all.playlistsIncomplete)
        XCTAssertEqual(all.picks.map { $0.pin.kind }, [.playlist, .localSmart, .smart, .playlist])
        XCTAssertEqual(Set(all.picks.map { $0.pin.id }).count, 4)
        XCTAssertEqual(all.picks[2].art.parts, ["album:a"])
        let older = try await load(" StaRS ")
        XCTAssertFalse(older.playlistsIncomplete)
        XCTAssertEqual(older.picks.map { $0.pin.kind }, [.playlist, .localSmart])
        let smartOnly = try await load()
        XCTAssertTrue(smartOnly.playlistsIncomplete)
        XCTAssertEqual(smartOnly.picks.map { $0.pin.kind }, [.localSmart, .smart])
        let withoutAccount = try await load()
        XCTAssertTrue(withoutAccount.playlistsIncomplete)
        XCTAssertEqual(withoutAccount.picks.map { $0.pin.kind }, [.playlist, .localSmart, .playlist])
        let offline = try await load()
        XCTAssertEqual(offline.picks.map { $0.pin.id }, [local.pin.id])
        do { _ = try await load(); XCTFail("Sign-out was swallowed") } catch DNError.signedOut {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testHomeShortcutsStayOrderedWithoutFetchingContent() async throws {
        let session = try await fixture(providers, challenge, token).link(name: "TV") { _ in }
        let rows: [HomeShelf] = [.requests, .forPlaylist, .byEar, .taste]
        let board = try await session.homeBoard(rows + rows)
        XCTAssertEqual(board.visible, rows)
        XCTAssertTrue(board.unavailable.isEmpty)
        XCTAssertEqual(board.visible.compactMap { $0.shortcut }, [.requests, .playlist, .byEar, .taste])
        XCTAssertEqual(calls.count, 3)
    }

    private func document(_ ids: String...) -> String {
        let rows = ids.enumerated().map { index, id in
            let source = id == "remote" ? "spotify" : "local"
            return """
            {"id":"\(id)","position":\(index),"track_name":"Song","artist_name":"Band","album_name":"Album",
             "track_source_id":"file","source_type":"\(source)","duration":35.25,"track_number":7,"disc_number":2}
            """
        }
        return """
        {"id":"p","name":"Mix","is_owner":true,"can_edit":true,"can_delete":true,
         "is_redacted":false,"kind":"own","updated_at":99,"track_count":\(rows.count),"tracks":[\(rows.joined(separator: ","))]}
        """
    }

    func testPlaylistCountsKeepOwnerAndRejectMissingOrInvalidTotals() {
        let rows: [Row] = [
            ["id": "a", "name": "Empty", "track_count": 0],
            ["id": "b", "name": "Weekly", "kind": "weekly_mix", "track_count": 12, "owner_name": "Sam"],
            ["id": "c", "name": "Older server"],
            ["id": "d", "name": "Invalid", "track_count": -1],
            ["id": "e", "name": "Invalid", "track_count": true],
            ["id": "f", "name": "Hidden", "track_count": 20, "is_redacted": true]
        ]
        let cards = playlistPicks(["playlists": rows])
        XCTAssertEqual(cards.map { $0.playlistTrackCount }, [0, 12, nil, nil, nil])
        XCTAssertEqual(cards[1].subtitle, "Sam")
        XCTAssertEqual(cards[1].replacingArt(CollectionArt()).playlistTrackCount, 12)
    }

    func testGeneratedPlaylistsAndSafeCoverRoutes() async throws {
        let api = try fixture(providers, challenge, token, """
        {"playlists":[
            {"id":"g","name":"Weekly","source_ref":"personal-mix:x","cover_urls":[
                "https://elsewhere.invalid/cover","/api/v3/library/albums/lib/artwork?token=ignored",
                "/api/v3/library/albums/lib/artwork","/api/v3/covers/release-group/a-b?size=200",
                "/api/v3/library/albums/../artwork","/api/v3/library/albums/a%2Fb/artwork"]},
            {"id":"p","name":"Saved","custom_cover_url":"https://elsewhere.invalid/file"},
            {"id":"x","name":"Hidden","is_redacted":true}]}
        """, "cover", "group", "art")
        let session = try await api.link(name: "TV") { _ in }
        let cards = try await BrowseSource(.playlists).load(session, layout: HomeLayout(), cursor: nil).picks
        XCTAssertEqual(cards.map { $0.shelf }, ["Playlists", "Generated playlists"])
        XCTAssertEqual(cards.first?.art.parts, ["playlist:p"])
        XCTAssertEqual(cards.last?.art.parts, ["album:lib", "group:a-b"])
        let invalid = try await session.artwork("album:../api")
        XCTAssertNil(invalid)
        for part in cards.flatMap({ $0.art.parts }) {
            let result = try await session.artwork(part)
            XCTAssertNotNil(result)
        }
        XCTAssertEqual(calls.dropFirst(4).map { $0.url!.absoluteString },
            [server + "/api/v3/playlists/p/cover", server + "/api/v3/covers/album/lib?size=500",
             server + "/api/v3/covers/release-group/a-b?size=500"])
        var gallery = CollectionGallery()
        gallery.remember(cards)
        let saved = try XCTUnwrap(cards.first)
        gallery.remember([], detail: saved.pin)
        XCTAssertEqual(gallery.art(saved.pin.id).parts, ["playlist:p"])
    }

    func testHomeCoversUseOnlyMissingSummariesAndKeepPinnedArtInLargeLibraries() async throws {
        let regular = Pin(.playlist, "s", "Regular"), smart = Pin(.smart, "s", "Stars")
        let layout = HomeLayout(pins: [regular, smart], shelves: [.playlists])
        let request = try XCTUnwrap(PinnedCovers(layout, headings: []))
        XCTAssertEqual(request.shelves, [.smart])
        XCTAssertEqual(PinnedCovers(layout, headings: [.playlists])?.shelves, [.playlists, .smart])
        XCTAssertNil(PinnedCovers(HomeLayout(pins: layout.pins, shelves: [.playlists, .smart]), headings: []))
        XCTAssertNil(PinnedCovers(HomeLayout(pins: [Pin(.localSmart, "s", "Local")]), headings: []))

        let api = try fixture(providers, challenge, token, """
            [{"id":"s","name":"Stars","min_rating":3,"track_count":2,
              "cover_urls":["/api/v3/covers/album/first","/api/v3/covers/album/second"]},
             {"id":"other","name":"Not pinned","min_rating":3,"track_count":1}]
            """, "missing")
        let session = try await api.link(name: "TV") { _ in }
        let result = try await request.load(session)
        XCTAssertEqual(result.count, 1)
        let row = try XCTUnwrap(result.first)
        XCTAssertEqual(row.art.parts, ["album:first", "album:second"])
        XCTAssertEqual(smart.id, row.pin.id)
        XCTAssertEqual(calls.count, 4)
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/smart-playlists")
        let unsupported = try await request.load(session)
        XCTAssertTrue(unsupported.isEmpty)

        let many = (1...80).map { Pick(Pin(.playlist, "p" + String($0), "List"), "", art: CollectionArt(playlist: ["cover_urls": ["/api/v3/covers/album/a" + String($0)]], id: "")) }
        let pinned = Pick(regular, "", art: CollectionArt(playlist: ["custom_cover_url": "present"], id: "s"))
        var cached = CollectionGallery()
        cached.remember(result)
        cached.remember(many + [pinned], pinned: [smart.id, regular.id])
        XCTAssertEqual(cached.art(regular.id).parts, ["playlist:s"])
        XCTAssertEqual(cached.art(smart.id), row.art)
        XCTAssertTrue(cached.art(many.last!.pin.id).parts.isEmpty)
    }

    func testSmartArtworkDeduplicatesAndPersistsOnlyFourAlbums() throws {
        let pin = Pin(.localSmart, "abc", "Local")
        let songs = ["", "a", "b", "b", "c", "d", "e"].map {
            Track(id: "song", title: "Private title", artistName: "", albumId: $0, albumTitle: "")
        }
        var gallery = CollectionGallery()
        gallery.remember([], detail: pin, songs: songs)
        let data = try JSONEncoder().encode(gallery)
        XCTAssertFalse(String(decoding: data, as: UTF8.self).contains("Private title"))
        var cached = try JSONDecoder().decode(CollectionGallery.self, from: data)
        XCTAssertEqual(cached.art(pin.id).parts, ["album:a","album:b","album:c","album:d"])
        XCTAssertTrue(cached.art(Pin(.smart, "abc", "DN").id).parts.isEmpty)
        cached.remember([], detail: pin)
        XCTAssertTrue(cached.art(pin.id).parts.isEmpty)
    }

    func testBulkRemovalKeepsOtherCopiesAndUnavailableRows() async throws {
        let initial = document("r1", "remote", "r2", "r3")
        let api = try fixture(providers, challenge, token, initial, initial, #"{"status":"ok","removed":2}"#, document("remote", "r2"))
        let session = try await api.link(name: "Phone") { _ in }
        let page = try await BrowseSource(.playlists, detail: Pin(.playlist, "p", "Mix")).load(session, layout: HomeLayout())
        let doc = try XCTUnwrap(page.playlistDocument)
        let entries = try XCTUnwrap(doc.visibleEntries(order: page.playlistOrder, tracks: page.tracks, visible: page.tracks))
        XCTAssertEqual(entries, ["r1", "r2", "r3"])
        XCTAssertNil(doc.visibleEntries(order: nil, tracks: page.tracks, visible: page.tracks))
        XCTAssertNil(doc.visibleEntries(order: page.playlistOrder, tracks: page.tracks, visible: Array(page.tracks.prefix(1))))
        let after = try await session.changePlaylist(doc, change: .removeRows([entries[0], entries[2]]))
        XCTAssertEqual(after?.entries.map(\.id), ["remote", "r2"])
        XCTAssertEqual(calls[5].url?.path, "/dn/api/v3/playlists/p/tracks/remove")
        XCTAssertEqual(calls[5].httpMethod, "POST")
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls[5].httpBody)) as? Row
        XCTAssertEqual(body?["track_ids"] as? [String], ["r1", "r3"])
    }

    func testEditPlaylistByEntryIncludingInaccessibleSongsAndDuplicates() async throws {
        let before = document("r1", "remote", "r3")
        let after = document("r3", "r1", "remote")
        let api = try fixture(providers, challenge, token, before, before, #"{"status":"ok","actual_position":0}"#, after,
                              after, #"{"status":"ok"}"#, document("r3", "remote"))
        let session = try await api.link(name: "TV") { _ in }
        let doc = try await session.playlistDetail("p")
        let row = try XCTUnwrap(doc.entries.last)
        let choices = try XCTUnwrap(doc.moves(row))
        XCTAssertEqual(choices.index("2"), 1)
        XCTAssertNil(choices.index("3"))
        let result = try await session.changePlaylist(doc, change: .move(row.id, to: XCTUnwrap(choices.index("1"))))
        let moved = try XCTUnwrap(result)
        XCTAssertEqual(moved.entries.map(\.id), ["r3", "r1", "remote"])
        XCTAssertEqual(calls[5].url?.path, "/dn/api/v3/playlists/p/tracks/reorder")
        XCTAssertEqual(calls[5].httpMethod, "PATCH")
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls[5].httpBody)) as? Row
        XCTAssertEqual(body?["track_id"] as? String, "r3")
        XCTAssertEqual(body?["new_position"] as? Int, 0)
        let removed = try await session.changePlaylist(moved, change: .remove("r1"))
        XCTAssertEqual(removed?.entries.map(\.id), ["r3", "remote"])
        XCTAssertEqual(calls[8].httpMethod, "DELETE")
        XCTAssertEqual(calls[8].url?.path, "/dn/api/v3/playlists/p/tracks/r1")
    }

    func testInlinePlaylistEditsKeepOccurrencesAndPlaybackTogether() async throws {
        let initial = document("r1", "remote", "r2")
        let moved = document("remote", "r2", "r1")
        let removed = document("r2", "r1")
        let renamed = removed.replacingOccurrences(of: "Mix", with: "Evening")
        let api = try fixture(providers, challenge, token, initial, initial, #"{"status":"ok","actual_position":2}"#,
                              moved, moved, #"{"status":"ok"}"#, removed, removed, renamed, renamed, #"{"status":"ok"}"#)
        let session = try await api.link(name: "Phone") { _ in }
        let page = try await BrowseSource(.playlists, detail: Pin(.playlist, "p", "Mix")).load(session, layout: HomeLayout())
        let before = try XCTUnwrap(page.playlistDocument)
        XCTAssertTrue(before.canEdit && before.canRename && before.canDelete)
        XCTAssertEqual(page.tracks.map(\.id), ["file", "file"])
        let reordered = try await session.changePlaylistPage(before, change: .move("r1", to: 2))
        let current = try XCTUnwrap(reordered?.playlistDocument)
        XCTAssertEqual(current.entries.map(\.id), ["remote", "r2", "r1"])
        guard case .missing? = reordered?.playlistOrder?.first else { return XCTFail("Unavailable entry was lost") }
        let remaining = try await session.changePlaylistPage(current, change: .remove("remote"))
        XCTAssertNil(remaining?.playlistOrder)
        XCTAssertEqual(remaining?.tracks.map(\.id), ["file", "file"])
        let changed = try await session.changePlaylistPage(XCTUnwrap(remaining?.playlistDocument), change: .rename("Evening"))
        let updated = try XCTUnwrap(changed?.playlistDocument)
        XCTAssertEqual(updated.pin.title, "Evening")
        let deleted = try await session.changePlaylistPage(updated, change: .delete)
        XCTAssertNil(deleted)
        XCTAssertEqual(calls.dropFirst(3).map(\.httpMethod),
                       ["GET", "GET", "PATCH", "GET", "GET", "DELETE", "GET", "GET", "PUT", "GET", "DELETE"])
    }

    func testInlinePlaylistReadOnlyFallbackAndStalePermissions() async throws {
        let full = document("r1", "r2")
        let restricted = full.replacingOccurrences(of: #""can_edit":true"#, with: #""can_edit":false"#)
        let partial = document("r1", "r1")
        let api = try fixture(providers, challenge, token, partial, full, restricted)
        let session = try await api.link(name: "Phone") { _ in }
        let list = BrowseSource(.playlists, detail: Pin(.playlist, "p", "Mix"))
        let readOnly = try await list.load(session, layout: HomeLayout())
        XCTAssertNil(readOnly.playlistDocument)
        XCTAssertEqual(readOnly.tracks.count, 2)
        let page = try await list.load(session, layout: HomeLayout())
        do {
            _ = try await session.changePlaylistPage(XCTUnwrap(page.playlistDocument), change: .remove("r1"))
            XCTFail("Permission changed")
        } catch is PlaylistChanged {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testPlaylistPreflightRejectsSameSecondChangesAndGeneratedOrPartialLists() async throws {
        let before = document("r1", "r2")
        let generated = before.replacingOccurrences(of: "own\"", with: "weekly_mix\"")
        let api = try fixture(providers, challenge, token, before, document("r2", "r1"), generated, generated,
                              document("r1", "r1"), #"{"playlists":[\#(generated),\#(before)]}"#)
        let session = try await api.link(name: "TV") { _ in }
        let doc = try await session.playlistDetail("p")
        do { _ = try await session.changePlaylist(doc, change: .delete); XCTFail() } catch is PlaylistChanged {}
        let mix = try await session.playlistDetail("p")
        XCTAssertFalse(mix.canEdit || mix.canDelete || mix.canRename)
        do { _ = try await session.changePlaylist(mix, change: .remove("r1")); XCTFail() } catch DNError.denied {}
        do { _ = try await session.playlistDetail("p"); XCTFail() } catch DNError.invalidResponse {}
        let list = try await session.editablePlaylists()
        XCTAssertEqual(list, [doc.pin])
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testCreateAppendRenameAndDeleteConfirmEachReceiptAndKeepDurationAndPinOrder() async throws {
        let empty = document()
        let full = document("r1", "r2")
        let renamed = full.replacingOccurrences(of: "Mix", with: "Saved")
        let api = try fixture(providers, challenge, token, empty, empty, full, full, full, renamed, renamed, #"{"status":"ok"}"#)
        let session = try await api.link(name: "TV") { _ in }
        let doc = try await session.createPlaylist(" Mix ")
        let songs = playlistTracks(try XCTUnwrap(JSONSerialization.jsonObject(with: Data(full.utf8)) as? Row))
        XCTAssertEqual(songs.map(\.durationSeconds), [35.25, 35.25])
        let result = try await session.changePlaylist(doc, change: .append(songs))
        let added = try XCTUnwrap(result)
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls[5].httpBody)) as? Row
        let rows = try XCTUnwrap(body?["tracks"] as? [Row])
        XCTAssertEqual(rows.count, 2)
        XCTAssertEqual(rows.last?["track_source_id"] as? String, "file")
        XCTAssertEqual(rows.first?["duration"] as? Double, 35.25)
        XCTAssertEqual(rows.first?["track_number"] as? Int, 7)
        XCTAssertEqual(rows.first?["disc_number"] as? Int, 2)
        let updated = try await session.changePlaylist(added, change: .rename("Saved"))
        let saved = try XCTUnwrap(updated)
        let album = Pin(.album, "p", "Album")
        var layout = HomeLayout(pins: [doc.pin, album])
        layout.reconcilePlaylist(saved.pin, deleted: false)
        XCTAssertEqual(layout.pins.map(\.title), ["Saved", "Album"])
        let deleted = try await session.changePlaylist(saved, change: .delete)
        XCTAssertNil(deleted)
        layout.reconcilePlaylist(saved.pin, deleted: true)
        XCTAssertEqual(layout.pins, [album])
        XCTAssertEqual(calls.dropFirst(3).compactMap(\.httpMethod), ["POST","GET","POST","GET","GET","PUT","GET","DELETE"])
    }

    func testWeeklyDiscoverOnlyPlaysLibraryAlbumsAndSavesByGroup() async throws {
        let group = "11111111-1111-4111-8111-111111111111"
        let album = #"{"title":"New","artist_name":"Band","musicbrainz_id":"\#(group)","local_id":"wrong","in_library":false}"#
        let api = try fixture(providers, challenge, token, """
            {"status":"kept_last_week","set":{"picks":[
            {"album":\(album),"reason":{"line":"Near X"},"state":"open"},
            {"album":{"title":"Mine","in_library":true,"local_id":"local"},"state":"arrived"},
            {"album":{"title":"Bad","musicbrainz_id":"../bad","local_id":"../x","in_library":true},"state":"open"}]}}
            """, #"{"release_group_mbid":"\#(group)","seeds":[{"name":"X"}],"found_by":"sound"}"#,
            "logout", #"{"items":[{"album":\#(album)}],"next_cursor":"c+1"}"#, "logout",
            #"{"items":[],"next_cursor":"c+1"}"#)
        let session = try await api.link(name: "TV") { _ in }
        let week = try await session.weekly(.week)
        XCTAssertTrue(week.note.contains("previous"))
        XCTAssertEqual(week.answered([]), 1)
        XCTAssertEqual(week.answered([group]), 2)
        let savedWeek = week.afterLater(.week, group: group, saved: true)
        XCTAssertEqual(savedWeek.answered([group]), 2)
        XCTAssertEqual(savedWeek.afterLater(.week, group: group, saved: false).answered([]), 1)
        XCTAssertEqual(week.albums.compactMap { $0.local?.key }, ["local"])
        let eligible = week.albums.filter(\.canSave)
        XCTAssertEqual(eligible.count, 1)
        let pick = try XCTUnwrap(eligible.first)
        XCTAssertEqual(pick.reason, "Near X")
        let why = try await session.pickReason(pick).text
        XCTAssertEqual(why, "Similar sound · X")
        try await session.setLater(pick, saved: true)
        XCTAssertEqual(week.afterLater(.week, group: group, saved: true).albums.first?.saved, true)
        XCTAssertEqual(calls[5].httpMethod, "PUT")
        XCTAssertEqual(calls[5].url?.path, "/dn/api/v3/discover/later/" + group)
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls[5].httpBody)) as? Row
        XCTAssertEqual(body?["artist_name"] as? String, "Band")
        let later = try await session.weekly(.later)
        try await session.setLater(XCTUnwrap(later.albums.first), saved: false)
        XCTAssertEqual(calls[7].httpMethod, "DELETE")
        XCTAssertTrue(later.afterLater(.later, group: group, saved: false).albums.isEmpty)
        let end = try await session.weekly(.later, cursor: later.next)
        XCTAssertNil(end.next)
        XCTAssertTrue(calls[8].url?.absoluteString.contains("cursor=c%2B1") == true)
    }

    func testPastPicksPreserveDatesAndWrongEvidenceOrMissingReceiptFails() async throws {
        let album = #"{"title":"New","musicbrainz_id":"11111111-1111-4111-8111-111111111111","requested":false}"#
        let api = try fixture(providers, challenge, token,
            #"{"items":[{"week_start_at":1700000000,"picks":[{"album":\#(album),"state":"asked"}]}]}"#,
            #"{"items":[{"album":\#(album)}]}"#, #"{"release_group_mbid":"x"}"#, "{}")
        let session = try await api.link(name: "TV") { _ in }
        let past = try await session.weekly(.past)
        let old = try XCTUnwrap(past.albums.first)
        XCTAssertEqual(old.status, "Requested")
        XCTAssertFalse(old.heading.isEmpty)
        XCTAssertFalse(old.canSave)
        let page = try await session.weekly(.further)
        let pick = try XCTUnwrap(page.albums.first)
        do { _ = try await session.pickReason(pick).text; XCTFail() } catch DNError.invalidResponse {}
        do { try await session.setLater(pick, saved: true); XCTFail() } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.dropFirst(3).compactMap(\.httpMethod), ["GET","GET","GET","PUT"])
    }

    func testUnifiedSearchKeepsLocalMatchesAndEscapesQuery() async throws {
        let client = try fixture(providers, challenge, token, """
{"artists":[{"kind":"artist","title":"R+B","id":"first","in_library":true,"disambiguation":"Band"},
        {"kind":"artist","title":"Other","id":"second","in_library":false}],
        "albums":[{"kind":"album","title":"Album","artist":"R+B","id":"a","in_library":true}],
        "tracks":[{"kind":"track","title":"One","id":"song","artist":"R+B","in_library":true,
        "track":{"album_id":"a","album_title":"Album","duration_seconds":12.75,"track_number":2,"disc_number":3}},
        {"kind":"track","title":"Duplicate","id":"song","in_library":true,"track":{"album_id":"a"}},
        {"kind":"track","title":"Remote","id":"remote","in_library":false,"track":{"album_id":"a"}},
        {"kind":"track","title":"Broken","id":"../song","in_library":true,"track":{"album_id":"a"}},
        {"kind":"track","title":"Missing details","in_library":true,"id":"other"}]}
""")
        let session = try await client.link(name: "TV") { _ in }
        let count = calls.count
        let empty = try await BrowseSource(.all).load(session, layout: HomeLayout())
        XCTAssertTrue(empty.picks.isEmpty)
        XCTAssertEqual(calls.count, count)
        let page = try await BrowseSource(.all, query: " R+B & Friends ").load(session, layout: HomeLayout())
        let url = try XCTUnwrap(calls.last?.url)
        XCTAssertEqual(url.path, "/dn/api/v3/search")
        XCTAssertTrue(url.absoluteString.contains("scope=library"))
        XCTAssertTrue(url.absoluteString.contains("R%2BB%20%26%20Friends"))
        XCTAssertEqual(page.picks.map { $0.pin.id }, ["artist:first", "album:a"])
        XCTAssertEqual(page.tracks.map { $0.id }, ["song"])
        XCTAssertEqual(page.tracks.first?.albumTitle, "Album")
        XCTAssertEqual(page.tracks.first?.trackNumber, 2)
        XCTAssertEqual(page.tracks.first?.discNumber, 3)
    }

    func testStationSourcesUseTheRightIdentifierAndSurvivePinning() async throws {
        let group = "11111111-1111-4111-8111-111111111111"
        let artist = "22222222-2222-4222-8222-222222222222"
        let client = try fixture(providers, challenge, token, """
        {"items":[{"id":"a","title":"Album","artist_name":"Band","release_group_mbid":"\(group)","artist_mbid":"\(artist)"}]}
        """, """
        {"items":[{"id":"b","name":"Band","artist_mbid":"\(artist)"}]}
        """, #"{"tracks":[]}"#)
        let session = try await client.link(name: "TV") { _ in }
        let albums = try await BrowseSource(.albums).load(session, layout: HomeLayout())
        let bands = try await BrowseSource(.artists).load(session, layout: HomeLayout())
        let original = try XCTUnwrap(albums.picks.first?.pin)
        let pin = try JSONDecoder().decode(Pin.self, from: JSONEncoder().encode(original))
        XCTAssertEqual(pin.libraryRadio?.key, "album:" + group)
        XCTAssertEqual(bands.picks.first?.pin.libraryRadio?.key, "artist:" + artist)
        XCTAssertNil(Pin(.artist, "b", "Band").libraryRadio)
        XCTAssertEqual(Pin(.playlist, "p:1", "Favorites").libraryRadio?.key, "playlist:p:1")
        let track = Track(id: "song:1", title: "Song", artistName: "Band", albumId: "a", albumTitle: "Album")
        XCTAssertEqual(track.pin.libraryRadio?.key, "track:song:1")
        let station = try XCTUnwrap(track.soundRadio)
        _ = try await session.open(try JSONDecoder().decode(Pin.self, from: JSONEncoder().encode(station)))
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? [String: Any]
        XCTAssertEqual(body?["seed_type"] as? String, "track")
        XCTAssertEqual(body?["seed_id"] as? String, "song:1")
        XCTAssertEqual(body?["sound_only"] as? Bool, true)
    }

    func testByEarSeedsUseTrimmedLibrarySearchAndKeepTheFirstMatch() async throws {
        let client = try fixture("""
            {"items":[
            {"id":"1","title":"First","artist_name":"Band","album_id":"album","album_title":"Album"},
            {"id":"1","title":"Duplicate","artist_name":"Band","album_id":"album","album_title":"Album"}
            ]}
            """)
        let session = DroppedNeedle.LibrarySession(client: client, token: "test", device: "Phone")
        let short = try await session.soundSeeds(" r ")
        XCTAssertTrue(short.isEmpty)
        XCTAssertTrue(calls.isEmpty)
        let songs = try await session.soundSeeds(" Rivers ")
        XCTAssertEqual(songs.map { $0.title }, ["First"])
        XCTAssertEqual(calls.count, 1)
        let url = try XCTUnwrap(calls.first?.url)
        XCTAssertEqual(url.path, "/dn/api/v3/library/tracks")
        let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertEqual(items?.first { $0.name == "q" }?.value, "Rivers")
        XCTAssertEqual(items?.first { $0.name == "limit" }?.value, "12")
    }

    func testByEarUsesDiscoverSeedAndKeepsSharedTagsOnSimilarTracks() async throws {
        let client = try fixture(providers, challenge, token, """
            {"sections":[{"content":{"shape":"sound_bench","sound_bench":{
            "seed":{"track_id":"seed","title":"First","artist_name":"A"}}}}]}
            """, """
            {"tracks":[{"track_id":"seed"},{"track_id":"../invalid"},{"track_id":"match","title":"Next",
            "artist_name":"B","shared_tags":["blue"," blue ","soul"],"closeness":"very_close","duration_seconds":44},
            {"track_id":"match"}]}
            """, "missing", #"{"error":"SOUND_ANALYSIS_OFF"}"#)
        let session = try await client.link(name: "TV") { _ in }
        let page = try await BrowseSource(.discover).load(session, layout: HomeLayout())
        XCTAssertEqual(page.soundSeed?.id, "seed")
        let rows = try await session.soundMatches("seed")
        XCTAssertEqual(rows.map { $0.track.id }, ["match"])
        XCTAssertEqual(rows.first?.tags, ["blue", "soul"])
        XCTAssertEqual(rows.first?.track.durationSeconds, 44)
        XCTAssertEqual(rows.first?.closeness, "Very close")
        XCTAssertEqual(rows.first?.closeness(in: .ja), "とても近い")
        XCTAssertEqual(rows.first?.closeness(in: .fr), "Très similaire")
        XCTAssertEqual(calls.last?.url?.absoluteString, server + "/api/v3/library/tracks/seed/similar?limit=10")
        do { _ = try await session.soundMatches("seed"); XCTFail() } catch SoundUnavailable.noData {}
        do { _ = try await session.soundMatches("seed"); XCTFail() } catch SoundUnavailable.disabled {}
    }

    func testSoundComparisonNeedsTwoFiniteSeriesAndOneScale() throws {
        let values = Array(repeating: 2.0, count: 200)
        let result = try SoundComparison(values, Array(repeating: 5, count: 200))
        XCTAssertEqual(result.seed.last, 0)
        XCTAssertEqual(result.match.last, 1)
        XCTAssertEqual(try SoundComparison(values, values).seed.first, 0.5)
        XCTAssertThrowsError(try SoundComparison(values, Array(values.dropLast())))
        XCTAssertThrowsError(try SoundComparison(values, Array(repeating: .nan, count: 200)))
    }

    func testStationFollowsQueueWithoutReplayingExcludedAndExternalTracks() async throws {
        let client = try fixture(providers, challenge, token, """
            {"tracks":[{"in_library":true,"local_file_id":"skip"},
            {"in_library":true,"local_file_id":"owned"},{"in_library":false,"local_file_id":"remote"},
            {"in_library":true,"local_file_id":"new"}]}
            """, #"{"tracks":[{"track_id":"a"}]}"#, "missing")
        let session = try await client.link(name: "TV") { _ in }
        let seed = Track(id: "seed", title: "Song", artistName: "A", albumId: "id", albumTitle: "Record")
        let station = Station(radio: try XCTUnwrap(seed.soundRadio)).voting("skip", .less)
        let queued = [Track(id: "owned", title: "", artistName: "", albumId: "", albumTitle: "")]
        let fresh = try await station.next(session, queue: queued)
        XCTAssertEqual(fresh.map { $0.id }, ["new"])
        let request = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertEqual(request?["sound_only"] as? Bool, true)
        XCTAssertEqual(request?["not_this"] as? [String], ["skip"])
        XCTAssertEqual(request?["count"] as? Int, 15)
        let trail = try await Station(.trail, seed: seed).next(session, queue: queued)
        XCTAssertEqual(trail.map { $0.id }, ["a"])
        XCTAssertEqual(calls[4].url?.absoluteString, server + "/api/v3/library/tracks/owned/similar?limit=50")
        XCTAssertEqual(calls.last?.url?.absoluteString, server + "/api/v3/library/tracks/a/similar?limit=50")
    }

    func testPinnedPlansRunOnlySavedStationsAndCustomMixes() async throws {
        let reply = #"{"tracks":[{"in_library":true,"local_file_id":"1","track_name":"First"},{"in_library":false,"local_file_id":"2"}]}"#
        let client = try fixture(providers, challenge, token, reply, reply)
        let session = try await client.link(name: "TV") { _ in }
        let station = Pin(.radio, "genre:Jazz", "Midnight radio")
        let daily = Pin(.mix, "slot", "Daily")
        let band = UUID().uuidString.lowercased()
        let mix = LibraryMix(title: "Trip", mode: .artists, seeds: [MixSeed(id: band, title: "Band", artist: "Band", artistId: band)])
        var layout = HomeLayout(pins: [station, daily, mix.pin])
        XCTAssertNil(layout.playbackPlan(daily))
        XCTAssertNil(layout.playbackPlan(mix.pin))
        layout.saveMix(mix)
        for pin in [station, mix.pin] {
            let request = try XCTUnwrap(layout.playbackPlan(pin))
            let songs = try await request.load(session)
            XCTAssertEqual(songs.map(\.id), ["1"])
            let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? [String: Any]
            XCTAssertEqual(body?["seed_type"] as? String, pin == station ? "genre" : "items")
            XCTAssertEqual(body?["mode"] as? String, "library")
            layout.toggle(pin)
            XCTAssertNil(layout.playbackPlan(pin))
        }
        XCTAssertEqual(calls.count, 5)
    }

    func testRadioStationsOnlyPlayLocalTracks() async throws {
        let client = try fixture(providers, challenge, token, """
{"sections":[{"content":{"shape":"shelves","shelves":[
            {"title":"Radio: R&B","radio_seed_type":"genre","radio_seed_id":"R&B: UK/US","items":[]},
            {"title":"Items","radio_seed_type":"items","radio_seed_id":"unsupported","items":[]}
        ]}}]}
""", """
{"tracks":[{"track_name":"First","artist_name":"Band","in_library":true,"local_file_id":"id:1","duration_s":62.5,"file_format":"aac","release_group_mbid":"22222222-2222-4222-8222-222222222222"},
            {"in_library":true,"local_file_id":"id:1"},{"in_library":false,"local_file_id":"id:2"},
            {"in_library":true,"local_file_id":"../id"},{"in_library":true}]}
""")
        let session = try await client.link(name: "TV") { _ in }
        let picks = try await session.discover()
        XCTAssertEqual(picks.count, 1)
        let pick = try XCTUnwrap(picks.first)
        XCTAssertEqual(pick.shelf, "Radio stations")
        XCTAssertEqual(pick.pin.title, "R&B")
        let station = try JSONDecoder().decode(Pin.self, from: JSONEncoder().encode(pick.pin))
        XCTAssertEqual(station, Pin(.genre, "R&B: UK/US", "R&B").libraryRadio)
        let page = try await session.open(station)
        XCTAssertEqual(page.items.map { $0.id }, ["id:1"])
        XCTAssertEqual(page.items.first?.format, "aac")
        XCTAssertEqual(page.items.first?.artworkKey, "group:22222222-2222-4222-8222-222222222222")
        let call = try XCTUnwrap(calls.last)
        XCTAssertEqual(call.httpMethod, "POST")
        XCTAssertEqual(call.url?.absoluteString, server + "/api/v3/discover/radio/plan")
        XCTAssertNotNil(call.value(forHTTPHeaderField: "Authorization"))
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(call.httpBody)) as? [String: Any]
        XCTAssertEqual(body?["seed_type"] as? String, "genre")
        XCTAssertEqual(body?["seed_id"] as? String, "R&B: UK/US")
        XCTAssertEqual(body?["mode"] as? String, "library")
        XCTAssertEqual(body?["count"] as? Int, 25)
        do { _ = try await session.open(Pin(.radio, "items:oops", "")); XCTFail() } catch {}
        XCTAssertEqual(calls.count, 5)
    }

    func testConversionProfileAndOpusFallback() async throws {
        let track = Track(id: "song:2", title: "", artistName: "", albumId: "", albumTitle: "")
        let client = try fixture(providers, challenge, token, #"{"conversion":"on"}"#)
        let session = try await client.link(name: "Phone") { _ in }
        let state = try await session.conversionState()
        XCTAssertEqual(state, "on")
        for rate in StreamQuality.rates {
            let quality = StreamQuality(codec: .opus, kbps: rate)
            XCTAssertEqual(StreamQuality(key: quality.key), quality)
            let opus = try session.stream(track, quality: quality)
            XCTAssertEqual(opus.url?.absoluteString, server + "/api/v3/stream/local/song:2?format=opus&max_bitrate=\(rate)")
            let fallback = try session.stream(track, quality: quality, opusSupported: false)
            XCTAssertEqual(fallback.url?.query, "format=mp3&max_bitrate=\(rate)")
            XCTAssertEqual(fallback.value(forHTTPHeaderField: "Authorization"), "Bearer test")
        }
        XCTAssertEqual(StreamQuality(key: "Opus-999"), StreamQuality())
        XCTAssertNil(try session.stream(track).url?.query)
    }

    func testDownloadPermissionAndOriginalFile() async throws {
        let track = Track(id: "song:2", title: "", artistName: "", albumId: "", albumTitle: "")
        let client = try fixture(providers, challenge, token, #"{"allowed":true}"#, #"{"allowed":false}"#)
        let session = try await client.link(name: "Phone") { _ in }
        let request = try await session.downloadRequest(track)
        XCTAssertEqual(calls.last?.url?.absoluteString, server + "/api/v3/download/access")
        XCTAssertEqual(request.url?.absoluteString, server + "/api/v3/download/local/track/song:2")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer test")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Accept-Encoding"), "identity")
        do { _ = try await session.downloadRequest(track); XCTFail("Disallowed") } catch DNError.denied {}
    }

    func testPartialHomeRefreshKeepsShuffleAndClearsRemovedFavorite() async throws {
        let page = #"{"items":[{"id":"song","title":"One","album_id":"a","artist_name":"Artist","album_title":"Album"}]}"#
        let session = try await fixture(providers, challenge, token, page, "missing", page,
            #"{"playlists":[{"id":"p","name":"Mix"}]}"#, #"{"items":[]}"#).link(name: "TV") { _ in }
        let first = try await session.homePicks([.shuffle, .playlists, .favorites])
        XCTAssertEqual(first.unavailable, [.playlists])
        let retried = first.replacing(try await session.homePicks(first.unavailable))
        XCTAssertEqual(retried.picks.map { $0.pin.key }, ["song", "p", "song"])
        XCTAssertTrue(retried.unavailable.isEmpty)
        let updated = retried.replacing(try await session.homePicks([.favorites]))
        XCTAssertEqual(updated.picks.map { $0.pin.key }, ["song", "p"])
        XCTAssertEqual(updated.picks.first?.shelf, HomeShelf.shuffle.title)
        XCTAssertEqual(calls.count, 8)
        XCTAssertEqual(calls.filter { $0.url?.absoluteString.contains("sort=random") == true }.count, 1)
    }

    func testHomeSkipsDisabledSourcesAndKeepsOrderOnPartialFailure() async throws {
        let api = try fixture(providers, challenge, token,
            #"{"sections":[{"key":"radio_sections","content":{"shape":"shelves","shelves":[{"title":"Radio: Rock","radio_seed_type":"genre","radio_seed_id":"Rock","items":[{"kind":"album","local_id":"dup","title":"duplicate"}]}]}},{"key":"daily_mixes","content":{"shape":"mixes","mixes":[{"id":"m","name":"Today","tracks":[{"local_track_id":"s","title":"Song"}]}]}}]}"#, #"{"error":"unavailable"}"#, #"{"playlists":[{"id":"p","name":"Pinned"}]}"#)
        let session = try await api.link(name: "TV") { _ in }
        let empty = try await session.homePicks([])
        XCTAssertTrue(empty.picks.isEmpty)
        let result = try await session.homePicks([.mixes, .top, .playlists, .stations])
        XCTAssertEqual(result.picks.map { $0.pin.title }, ["Today", "Pinned", "Rock"])
        XCTAssertEqual(result.unavailable, [.top])
        XCTAssertEqual(calls.dropFirst(3).compactMap { $0.url?.lastPathComponent }, ["discover", "home", "playlists"])
    }

    func testApprovalAndPlayback() async throws {
        let page = #"{"items":[{"id":"track:1","title":"Title","artist_name":"Artist","album_id":"a","album_title":"Album"}],"next":"more"}"#
        let client = try fixture(providers, challenge, #"{"error":"slow_down"}"#, #"{"error":"authorization_pending"}"#, token, page)
        let session = try await client.link(name: "TV") { link in
            XCTAssertEqual(link.qr, self.server + "/connect/device#code=ABC-234")
        }
        XCTAssertEqual(delays, [2, 7, 7])
        XCTAssertEqual(calls.first?.url?.absoluteString, server + "/api/v3/auth/providers?client_id=otohari-tv")
        XCTAssertTrue(calls.allSatisfy { $0.value(forHTTPHeaderField: "Authorization") == nil })
        let result = try await session.tracks(favorites: true, cursor: "a&b+c")
        XCTAssertEqual(result.next, "more")
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("favorites=true&after=a%26b%2Bc") == true)
        let media = try session.stream(XCTUnwrap(result.items.first))
        XCTAssertEqual(media.url?.absoluteString, server + "/api/v3/stream/local/track:1")
        XCTAssertEqual(media.value(forHTTPHeaderField: "Authorization"), "Bearer test")
    }

    func testHiddenRecentSkipsFetchingTracks() async throws {
        let session = try await fixture(providers, challenge, token, #"{"items":[]}"#).link(name: "TV") { _ in }
        let home = BrowseSource(.home)
        let page = try await home.load(session, layout: HomeLayout(recent: false))
        XCTAssertTrue(page.tracks.isEmpty)
        XCTAssertEqual(calls.count, 3)
        _ = try await home.load(session, layout: HomeLayout())
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("sort=date_added") == true)
    }

    func testOldServer() async throws {
        do { _ = try await fixture("{}").link(name: "TV") { _ in XCTFail() }; XCTFail() }
        catch DNError.unsupported { XCTAssertEqual(calls.count, 1) }
    }

    @MainActor func testDeviceApprovalWaitsForForegroundAndReusesCodeOnLostConnection() async throws {
        let client = try fixture(providers, challenge, "lost-network", token)
        let pairing = try await client.pairing()
        var foregroundChecks = 0
        var displayed = 0
        _ = try await pairing.start(name: "Phone", canPoll: {
            foregroundChecks += 1
            return foregroundChecks > 2
        }) { _ in displayed += 1 }
        XCTAssertEqual(displayed, 1)
        XCTAssertEqual(delays, [2, 1, 1, 4])
        XCTAssertEqual(calls.compactMap { $0.url?.lastPathComponent }, ["providers", "device", "token", "token"])
        XCTAssertEqual(calls[2].httpBody, calls[3].httpBody)
    }

    func testDeviceApprovalExpiresInBackgroundWithoutAPoll() async throws {
        let client = try fixture(providers, challenge.replacingOccurrences(of: ":60", with: ":4"))
        let pairing = try await client.pairing()
        do {
            _ = try await pairing.start(name: "Phone", canPoll: { false }) { _ in }
            XCTFail()
        } catch DNError.expired {
            XCTAssertEqual(calls.count, 2)
            XCTAssertEqual(delays, [2, 1, 1])
        }
    }

    func testDeviceApprovalDoesNotRetryCertificateFailures() async throws {
        do {
            _ = try await fixture(providers, challenge, "untrusted", token).link(name: "Phone") { _ in }
            XCTFail()
        } catch let error as URLError {
            XCTAssertEqual(error.code, .serverCertificateUntrusted)
            XCTAssertEqual(calls.count, 3)
        }
    }

    func testNoPollAfterExpiry() async throws {
        do {
            _ = try await fixture(providers, challenge.replacingOccurrences(of: ":60", with: ":1")).link(name: "TV") { _ in }
            XCTFail()
        } catch DNError.expired { XCTAssertEqual(calls.count, 2) }
    }

    func testNoForeignApproval() async throws {
        do {
            _ = try await fixture(providers, challenge.replacingOccurrences(of: "music.example", with: "evil.example"))
                .link(name: "TV") { _ in XCTFail() }
            XCTFail()
        } catch DNError.invalidResponse { XCTAssertEqual(calls.count, 2) }
    }

    func testDeclineStopsPolling() async throws {
        do {
            _ = try await fixture(providers, challenge, #"{"error":"access_denied"}"#).link(name: "TV") { _ in }
            XCTFail()
        } catch DNError.denied { XCTAssertEqual(calls.count, 3) }
    }

    func testQRMustUseReturnedCode() async throws {
        do {
            let changed = challenge.replacingOccurrences(of: "#code=ABC-234", with: "#code=BAD-444")
            _ = try await fixture(providers, changed).link(name: "TV") { _ in XCTFail() }
            XCTFail()
        } catch DNError.invalidResponse { XCTAssertEqual(calls.count, 2) }
    }

    func testInvalidServers() {
        for invalid in ["http://example.org", "https://name:password@example.org", "https://example.org/dn?key=x"] {
            XCTAssertThrowsError(try DroppedNeedle(address: invalid, clientID: "otohari-tv"))
        }
    }

    func testRejectAppPassword() async throws {
        do {
            _ = try await fixture(providers, challenge, token.replacingOccurrences(of: "device_session", with: "app_password"))
                .link(name: "TV") { _ in }
            XCTFail()
        } catch DNError.invalidResponse { XCTAssertEqual(calls.count, 3) }
    }
    func testDailyMixWithOnlyRecommendationsCanBeOpenedWithoutPlaying() async throws {
        let daily = """
        {"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[
            {"id":"slot","name":"Fresh","tracks":[
            {"title":"Away","artist_name":"A & B","local_track_id":"../unsafe","album":{"title":"New album","artist_name":"Band","musicbrainz_id":"22222222-2222-4222-8222-222222222222","local_id":"x","in_library":false,"requested":true}},
            {"title":"Deep cut","artist_name":"Artist","recording_mbid":"33333333-3333-4333-8333-333333333333","album":{"title":"Owned","local_id":"disc","in_library":true}},
            {"title":"Unknown","local_track_id":42}]},
            {"id":"empty","name":"Empty","tracks":[]}]}}]}
        """
        let session = try await fixture(providers, challenge, token, daily, daily, "{}").link(name: "TV") { _ in }
        let board = try await session.homePicks([.mixes])
        XCTAssertEqual(board.picks.count, 1)
        let pick = try XCTUnwrap(board.picks.first)
        XCTAssertTrue(pick.tracks.isEmpty)
        XCTAssertEqual(pick.mix?.summary, "0 in library · 3 new")
        XCTAssertEqual(pick.dailyMixPage?.mix?.entries.count, 3)
        XCTAssertTrue(try XCTUnwrap(pick.dailyMixPage).tracks.isEmpty)
        XCTAssertEqual(pick.art.parts, ["group:22222222-2222-4222-8222-222222222222", "album:disc"])
        let page = try await BrowseSource(.home, detail: pick.pin).load(session, layout: HomeLayout())
        XCTAssertTrue(page.tracks.isEmpty)
        var gallery = CollectionGallery()
        gallery.remember([], detail: pick.pin, songs: page.tracks, mix: page.mix)
        XCTAssertEqual(gallery.art(pick.pin.id), pick.art)
        let rows = try XCTUnwrap(page.mix).entries
        XCTAssertEqual(rows.map(\.title), ["Away", "Deep cut", "Unknown"])
        XCTAssertTrue(rows.allSatisfy { $0.queueIndex == nil })
        XCTAssertNil(rows[0].localAlbum)
        XCTAssertEqual(rows[0].details?.requested, true)
        XCTAssertEqual(rows[0].details?.artist, "Band")
        XCTAssertEqual(rows[1].localAlbum?.key, "disc")
        XCTAssertNil(rows[2].sample)
        XCTAssertFalse(String(decoding: try JSONEncoder().encode(pick.pin), as: UTF8.self).contains("Deep cut"))
        XCTAssertEqual(calls.count, 5)
        let samples = try await session.previews(XCTUnwrap(rows[0].sample))
        XCTAssertTrue(samples.isEmpty)
        let url = try XCTUnwrap(calls.last?.url)
        XCTAssertEqual(url.path, "/dn/api/v3/discover/track-preview")
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertEqual(query?.first { $0.name == "artist" }?.value, "A & B")
        XCTAssertEqual(query?.first { $0.name == "track" }?.value, "Away")
    }

    func testDailyMixSurvivesPinReloadAndRotatesWithoutRewritingTheQueue() async throws {
        let group = "22222222-2222-4222-8222-222222222222"
        let daily = """
        {"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[
        {"id":"slot","name":"First day","tracks":[
        {"kind":"artist","local_track_id":"one","title":"First","artist_name":"Band","file_format":"FLAC",
         "duration_seconds":197,"album":{"title":"Record","local_id":"a","musicbrainz_id":"\(group)"}},
        {"kind":"new","title":"Not owned","album":{"title":"Other"}},
        {"kind":"sound","local_track_id":"two","title":"Second","duration_seconds":210,"format":"opus"}]}]}}]}
        """
        let fresh = daily.replacingOccurrences(of: "First day", with: "Next day")
            .replacingOccurrences(of: "\"one\"", with: "\"new\"")
        let session = try await fixture(providers, challenge, token, daily, fresh, #"{"sections":[]}"#)
            .link(name: "TV") { _ in }
        let board = try await BrowseSource(.discover).load(session, layout: HomeLayout())
        let rows = DiscoverLayout().rows(board.picks, board.guides)
        let pick = try XCTUnwrap(rows.first { $0.block == .mixes }?.rows.first)
        var pinned = HomeLayout(pins: [Pin(.playlist, "slot", "My playlist")])
        pinned.toggle(pick.pin)
        let suite = UUID().uuidString
        let prefs = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { prefs.removePersistentDomain(forName: suite) }
        let owner = "pins.v1." + String(repeating: "a", count: 64)
        try HomeStorage(defaults: prefs, key: owner).save(pinned, replacing: HomeLayout())
        let damaged = Data("unknown version".utf8)
        prefs.set(damaged, forKey: owner + ".smart")
        var home = HomeStorage(defaults: prefs, key: owner)
        var restored = home.recover()
        XCTAssertFalse(home.canSaveSmart)
        XCTAssertTrue(home.canPin)
        let previous = restored
        let selection = try XCTUnwrap(pick.dailyMixPage)
        XCTAssertEqual(selection.tracks.map(\.id), ["one", "two"])
        XCTAssertEqual(selection.mix?.entries.map(\.queueIndex), [0, nil, 1])
        XCTAssertNil(Pick(pick.pin, "Pinned").dailyMixPage)
        XCTAssertEqual(calls.count, 4)
        XCTAssertEqual(pick.tracks.map(\.id), ["one", "two"])
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(suite)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let queue = try XCTUnwrap(QueueCache(owner: owner, directory: directory))
        queue.save(QueueSnapshot(tracks: pick.tracks, index: 1, offsetMs: 17500, repeatMode: 0, next: nil))
        let source = BrowseSource(.home, detail: restored.pins.last)
        let opened = try await source.load(session, layout: restored)
        XCTAssertEqual(opened.tracks.map(\.id), ["new", "two"])
        XCTAssertEqual(opened.mix?.entries.map(\.queueIndex), [0, nil, 1])
        XCTAssertEqual(opened.mix?.entries.first?.sample?.title, "First")
        XCTAssertEqual(opened.tracks.compactMap(\.format), ["flac", "opus"])
        let song = try XCTUnwrap(opened.tracks.first)
        XCTAssertEqual(song.albumPin?.libraryRadio?.key, "album:" + group)
        XCTAssertEqual(song.durationSeconds, 197)
        let stream = try session.stream(song, quality: StreamQuality(codec: .mp3, kbps: 320))
        XCTAssertEqual(stream.url?.absoluteString, server + "/api/v3/stream/local/new?format=mp3&max_bitrate=320")
        restored.refreshDailyMixes([], opened: opened.dailyMix)
        try home.save(restored, replacing: previous)
        let titles = home.recover().pins.map(\.title)
        XCTAssertEqual(titles, ["My playlist", "Next day"])
        XCTAssertEqual(prefs.data(forKey: owner + ".smart"), damaged)
        var edited = restored
        edited.saveSmart(DeviceList(title: "Local", rules: SmartRules(extras: [.genre: "Soul"])))
        XCTAssertThrowsError(try home.save(edited, replacing: restored))
        XCTAssertEqual(prefs.data(forKey: owner + ".smart"), damaged)
        pinned.refreshDailyMixes([Pick(try XCTUnwrap(opened.dailyMix), "")])
        XCTAssertEqual(restored.pins, pinned.pins)
        let missing = try await source.load(session, layout: restored)
        XCTAssertTrue(missing.tracks.isEmpty)
        restored.refreshDailyMixes([], opened: missing.dailyMix)
        XCTAssertEqual(restored.pins, pinned.pins)
        let reopened = try XCTUnwrap(QueueCache(owner: owner, directory: directory))
        let recovery = await reopened.load()
        let resumed = try XCTUnwrap(recovery?.current)
        XCTAssertEqual(resumed.tracks, pick.tracks)
        XCTAssertEqual(resumed.index, 1)
        XCTAssertEqual(resumed.offsetMs, 17500)
        XCTAssertEqual(calls.dropFirst(3).compactMap { $0.url?.path }, Array(repeating: "/dn/api/v3/discover", count: 3))
    }

    func testOnlyConfirmedHistoryRefreshesListeningFilters() async throws {
        let counted = #"{"accepted":true,"scrobbled":true}"#
        let session = try await fixture(providers, challenge, token, counted, counted, "{}", #"{"accepted":true,"scrobbled":false}"#,
            #"{"accepted":true,"scrobbled":1}"#, #"{"accepted":false,"scrobbled":true}"#, "", counted)
            .link(name: "TV") { _ in }
        for operation in ["start", "progress"] + Array(repeating: "stop", count: 6) {
            let recorded = try await session.report(operation, payload: Data("{}".utf8))
            XCTAssertEqual(recorded, calls.count == 11)
        }
        XCTAssertEqual(calls.count, 11)
        XCTAssertFalse(BrowseSource(.tracks, account: AccountRules()).usesPlayHistory)
        for field in [RuleField.last, .plays] {
            let group = AccountRules(rules: [RuleField.favorite.rule(), field.rule()], any: true)
            XCTAssertTrue(BrowseSource(.tracks, account: group).usesPlayHistory)
            XCTAssertFalse(BrowseSource(.artists, account: group).usesPlayHistory)
        }
    }

    func testMixAdvanceReportsOneEligibleStopBeforeTheNextStart() async throws {
        let accepted = #"{"accepted":true}"#
        let session = try await fixture(providers, challenge, token, accepted, accepted, accepted, accepted)
            .link(name: "TV") { _ in }
        let first = UUID(), second = UUID()
        var history = PlaybackHistory()
        var events = history.observe(first, id: "one", position: 0, length: 12000, playing: true, now: 0)
        events += history.observe(first, id: "one", position: 5500, length: 12000, playing: true, now: 5000, heartbeat: true)
        events += history.finish(first, position: 0, length: nil, now: 11500, reason: .advanced)
        events += history.finish(first, position: nil, length: nil, now: 11500, reason: .ended)
        events += history.observe(second, id: "two", position: 0, length: 12000, playing: true, now: 11500)
        for event in events {
            let body = try JSONSerialization.data(withJSONObject: event.body(device: session.device))
            try await session.report(event.operation, payload: body)
        }
        let reports = Array(calls.dropFirst(3))
        XCTAssertEqual(reports.compactMap { $0.url?.path },
                       ["start", "progress", "stop", "start"].map { "/dn/api/v3/playback/" + $0 })
        let bodies = try reports.map { try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap($0.httpBody)) as? Row) }
        XCTAssertEqual(bodies.map { $0.text("track_id") }, ["one", "one", "one", "two"])
        XCTAssertTrue(bodies.allSatisfy { $0.text("device") == "TV" && $0.text("source") == "local" })
        let stop = try XCTUnwrap(bodies.first { $0["ignore_scrobble"] != nil })
        XCTAssertEqual(stop["ignore_scrobble"] as? Bool, false)
        XCTAssertEqual(stop["position_ms"] as? Int, 12000)
    }

    func testIsolatePinsAndRefreshDailyMix() async throws {
        let mix = """
        {"sections":[{"content":{"shape":"mixes","mixes":[
          {"id":"slot","name":"Today","tracks":[{"local_track_id":"new","title":"New track"}]}]}}]}
        """
        let client = try fixture(providers, challenge, token, #"{"id":"first"}"#, #"{"id":"second"}"#, mix, "{}")
        let account = try await client.link(name: "Living room") { _ in }
        let first = try await account.homeScope()
        let second = try await account.homeScope()
        XCTAssertNotEqual(first, second)
        let current = try await account.open(Pin(.mix, "slot", "Yesterday"))
        XCTAssertEqual(current.items.first?.id, "new")
        try await account.report("start", payload: Data("{}".utf8))
        XCTAssertEqual(calls.last?.url?.absoluteString, server + "/api/v3/playback/start")
        XCTAssertEqual(calls.last?.value(forHTTPHeaderField: "Authorization"), "Bearer test")
        XCTAssertEqual(calls.last?.httpMethod, "POST")
    }

    func testContinuationKeepsSourceAndRejectsDuplicates() async throws {
        let response = """
        {"items":[{"id":"a","title":"One","album_id":"A","artist_name":"Artist","album_title":"Test"},
        {"id":"b","title":"Two","album_id":"A","artist_name":"Artist","album_title":"Test"}]}
        """
        let account = try await fixture(providers, challenge, token, response).link(name: "TV") { _ in }
        let next = QueueContinuation(cursor: "x+y", favorites: false, recent: false, source: Pin(.album, "A", "Test"))
        let page = try await next.load(account)
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("album_id=A") == true)
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("after=x%2By") == true)
        XCTAssertEqual(page.additions(to: Array(page.items.prefix(1))).map(\.id), ["b"])
        XCTAssertTrue(page.additions(to: page.items).isEmpty)
    }

    func testLibrarySearchKeepsParentAndQueueSeparate() async throws {
        let albums = #"{"items":[{"id":"a","title":"Blue","artist_name":"One"}],"next":"x+y"}"#
        let empty = #"{"items":[]}"#
        let session = try await fixture(providers, challenge, token, albums, empty, empty, empty).link(name: "TV") { _ in }
        let layout = HomeLayout()
        let list = BrowseSource(.albums, query: " A+B & C ")
        let page = try await list.load(session, layout: layout)
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("q=A%2BB%20%26%20C") == true)
        XCTAssertNil(list.continuation(page.next))
        _ = try await list.load(session, layout: layout, cursor: page.next)
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("after=x%2By") == true)
        let opened = BrowseSource(.albums, detail: try XCTUnwrap(page.picks.first?.pin), query: list.query)
        _ = try await opened.load(session, layout: layout)
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("album_id=a") == true)
        XCTAssertFalse(calls.last?.url?.absoluteString.contains("q=") == true)
        let queue = try XCTUnwrap(BrowseSource(.favorites, query: "Rock + Pop").continuation("a+b"))
        _ = try await queue.load(session)
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("q=Rock%20%2B%20Pop") == true)
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("favorites=true") == true)
    }

    func testGenresAndLyrics() async throws {
        let session = try await fixture(providers, challenge, token,
            #"{"items":[{"name":"R&B/Soul","track_count":7},{"name":"Rock","track_count":3}]}"#,
            #"{"items":[]}"#, #"{"lines":[{"text":"A"},{"text":"B"}]}"#).link(name: "TV") { _ in }
        let page = try await BrowseSource(.genres, query: "soul").load(session, layout: HomeLayout())
        XCTAssertEqual(page.picks.count, 1)
        let genre = try XCTUnwrap(page.picks.first?.pin)
        XCTAssertEqual(genre.detail, "7 tracks")
        _ = try await session.open(genre)
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("genre=R%26B/Soul") == true)
        let track = Track(id: "1", title: "Title", artistName: "Artist", albumId: "", albumTitle: "")
        let text = try await session.lyrics(track).map(\.text).joined(separator: "\n")
        XCTAssertEqual(text, "A\nB")
        XCTAssertEqual(calls.last?.url?.absoluteString, server + "/api/v3/library/tracks/1/lyrics")
    }

    func testSessionRoundTripAndSignOut() async throws {
        let session = try await fixture(providers, challenge, token, "logout").link(name: "TV") { _ in }
        try session.saveToVault { data in
            let restored = try DroppedNeedle.restore(data, clientID: "otohari-tv")
            let request = try restored.stream(Track(id: "1", title: "", artistName: "", albumId: "", albumTitle: ""))
            XCTAssertEqual(request.url?.absoluteString, server + "/api/v3/stream/local/1")
            XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer test")
            XCTAssertThrowsError(try DroppedNeedle.restore(data, clientID: "otohari"))
        }
        try await session.revoke()
        XCTAssertEqual(calls.last?.url?.absoluteString, server + "/api/v3/auth/logout")
        XCTAssertEqual(calls.last?.httpMethod, "POST")
        XCTAssertEqual(calls.last?.value(forHTTPHeaderField: "Authorization"), "Bearer test")
    }

    func testQueuePositionsKeepDuplicateTracks() {
        XCTAssertEqual(queueInsertion(size: 5, current: 1, playNext: true), 2)
        XCTAssertEqual(queueInsertion(size: 5, current: 1, playNext: false), 5)
        XCTAssertEqual(queueInsertion(size: 5, current: 4, playNext: true), 5)
        XCTAssertNil(queueInsertion(size: 1, current: 2, playNext: true))
    }

    func testFavoriteStatusRecoversStalePlaylistMetadataByFileID() async throws {
        let song = Track(id: "x", title: "Imported title", artistName: "", albumId: "old", albumTitle: "")
        let empty = #"{"items":[]}"#
        let session = try await fixture(providers, challenge, token,
            empty, #"{"items":[{"id":"x","favorite":true}]}"#,
            empty, empty, #"{"items":[{"id":"y","favorite":true},{"id":"x","favorite":false}]}"#
        ).link(name: "Phone") { _ in }
        let renamed = try await session.favoriteStatus(song)
        XCTAssertEqual(renamed, true)
        XCTAssertEqual(calls.last?.url?.query, "limit=40&album_id=old")
        let moved = try await session.favoriteStatus(song)
        XCTAssertEqual(moved, false)
        XCTAssertEqual(calls.last?.url?.query, "limit=40&q=Imported%20title")
    }

    func testFavoriteStatusRequiresOneExactLocalMatch() async throws {
        let song = Track(id: "a_b", title: "Live + Demo", artistName: "", albumId: "copy", albumTitle: "")
        let session = try await fixture(providers, challenge, token,
            #"{"items":[{"id":"other","favorite":false},{"id":"a_b","favorite":true}]}"#,
            #"{"items":[{"id":"a_b","favorite":false}]}"#,
            #"{"items":[{"id":"other","favorite":true}]}"#,
            #"{"items":[]}"#, #"{"items":[]}"#,
            #"{"items":[{"id":"a_b","favorite":1}]}"#,
            #"{"items":[{"id":"a_b","favorite":false},{"id":"a_b","favorite":true}]}"#
        ).link(name: "TV") { _ in }
        let expected: [Bool?] = [true, false, nil, nil, nil]
        for state in expected {
            let status = try await session.favoriteStatus(song)
            XCTAssertEqual(status, state)
            XCTAssertEqual(calls.last?.httpMethod, "GET")
            XCTAssertEqual(calls[3].url?.absoluteString, server + "/api/v3/library/tracks?limit=40&album_id=copy&q=Live%20%2B%20Demo")
        }
        let blank = Track(id: "other", title: "", artistName: "", albumId: "", albumTitle: "")
        let unknown = try await session.favoriteStatus(blank)
        XCTAssertNil(unknown)
        XCTAssertEqual(calls.count, 10)
    }

    func testPreferencesAreScopedAndFollowMergedIds() async throws {
        let track = Track(id: "a_b", title: "Song", artistName: "Artist", albumId: "a", albumTitle: "Album")
        let session = try await fixture(providers, challenge, token, #"{"tracks":{"a_b":2}}"#,
            #"{"kind":"track","item_id":"merged","rating":5}"#,
            #"{"kind":"track","item_id":"merged","favorited":false}"#,
            #"{"kind":"track","item_id":"merged","rating":0}"#).link(name: "Phone") { _ in }
        let stars = try await session.rating(track)
        XCTAssertEqual(stars, 2)
        XCTAssertEqual(calls.last?.url?.absoluteString, server + "/api/v3/ratings/lookup")
        let updated = try await session.rate(track, stars: 5)
        XCTAssertEqual(updated, 5)
        XCTAssertEqual(calls.last?.url?.absoluteString, server + "/api/v3/ratings/track/a_b")
        XCTAssertEqual(calls.last?.httpMethod, "PUT")
        let liked = try await session.favorite(track, enabled: false)
        XCTAssertFalse(liked)
        XCTAssertEqual(calls.last?.url?.absoluteString, server + "/api/v3/favorites/track/a_b")
        XCTAssertEqual(calls.last?.value(forHTTPHeaderField: "Authorization"), "Bearer test")
        let clear = try await session.rate(track, stars: 0)
        XCTAssertEqual(clear, 0)
        do { _ = try await session.rate(track, stars: 6); XCTFail() } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 7)
    }

    func testSimilarPinsUseFreshLocalMatchesAndTimedLyrics() async throws {
        let matches = """
            {"tracks":[{"track_id":"seed"},{"track_id":"bad/id"},
            {"track_id":"local","title":"One","album_id":"A"},{"track_id":"local"}]}
            """
        let session = try await fixture(providers, challenge, token, matches,
            #"{"lines":[{"text":"A","start_seconds":2.75},{"text":"B","start_seconds":-1}]}"#).link(name: "TV") { _ in }
        let pin = Track(id: "seed", title: "Song", artistName: "Artist", albumId: "a", albumTitle: "Album").similarPin
        let page = try await session.open(pin)
        XCTAssertEqual(page.items.map(\.id), ["local"])
        XCTAssertEqual(calls.last?.url?.absoluteString, server + "/api/v3/library/tracks/seed/similar?limit=30")
        let lines = try await session.lyrics(XCTUnwrap(page.items.first))
        XCTAssertEqual(lines.first?.start, 2.75)
        XCTAssertNil(lines.last?.start)
    }

    func testHomeShuffleKeepsFiltersButStartsWithAFreshCursor() async throws {
        let page = #"{"items":[{"id":"song","title":"One","album_id":"a","artist_name":"Artist","album_title":"Album"}],"next":"ordered"}"#
        let random = page.replacingOccurrences(of: "ordered", with: "random+x")
        let end = #"{"items":[]}"#
        let session = try await fixture(providers, challenge, token, page, random, end, page, random, end,
                                        page, random, end, page, random, end).link(name: "TV") { _ in }
        let shelves: [HomeShelf] = [.favorites, .rated, .tracks, .shuffle]
        for shelf in shelves {
            let board = try await session.homePicks([shelf])
            XCTAssertEqual(board.continuation(shelf)?.cursor, "ordered")
            let query = try XCTUnwrap(board.shuffleSource(shelf))
            let (_, continuation) = try await query.shuffled(session)
            XCTAssertFalse(calls.last?.url?.absoluteString.contains("after=") == true)
            _ = try await XCTUnwrap(continuation).load(session)
            XCTAssertTrue(calls.last?.url?.absoluteString.contains("after=random%2Bx") == true)
            for request in calls.suffix(2) {
                let url = try XCTUnwrap(request.url?.absoluteString)
                XCTAssertEqual(url.components(separatedBy: "sort=").count, 2)
                XCTAssertTrue(url.contains("sort=random"))
                XCTAssertFalse(url.contains("order="))
                XCTAssertEqual(url.contains("favorites=true"), shelf == .favorites)
                XCTAssertEqual(url.contains("rating=4"), shelf == .rated)
                if shelf == .rated { XCTAssertTrue(url.contains("rating_mode=at_least")) }
            }
            XCTAssertEqual(board.continuation(shelf)?.cursor, "ordered")
            XCTAssertNil(board.shuffleSource(.listens))
        }
    }

    func testShuffleAcrossPagesKeepsSearchAndScope() async throws {
        let page = #"{"items":[{"id":"song","title":"One","album_id":"a","artist_name":"Artist","album_title":"Album"}],"next":"random+x"}"#
        let session = try await fixture(providers, challenge, token, page, #"{"items":[]}"#, page).link(name: "TV") { _ in }
        let (_, next) = try await BrowseSource(.favorites, query: "bar").shuffled(session)
        XCTAssertFalse(calls.last?.url?.absoluteString.contains("after=") == true)
        _ = try await XCTUnwrap(next).load(session)
        let url = try XCTUnwrap(calls.last?.url?.absoluteString)
        XCTAssertTrue(url.contains("after=random%2Bx"))
        XCTAssertTrue(url.contains("sort=random"))
        XCTAssertTrue(url.contains("favorites=true"))
        XCTAssertTrue(url.contains("q=bar"))
        XCTAssertFalse(url.contains("seed="))
        _ = try await BrowseSource(.albums, detail: Pin(.album, "a", "A")).shuffled(session)
        let album = try XCTUnwrap(calls.last?.url?.absoluteString)
        XCTAssertTrue(album.contains("album_id=a"))
        XCTAssertTrue(album.contains("sort=random"))
        XCTAssertFalse(album.contains("sort=album"))
    }
}

extension ClientTests {
    func testReplayGainPerFieldFallbackAndSavedQueueCompatibility() async throws {
        let session = try await fixture(providers, challenge, token, """
        {"items":[{"id":"one","title":"Song","artist_name":"Artist","album_title":"A","album_id":"abc",
                   "replaygain_track_peak":0.8,"replaygain_album_gain":-6.0206,"replaygain_album_peak":"bad"}]}
        """, #"{"track_gain_db":6.0206,"track_peak":true,"album_gain_db":"bad","album_peak":-1}"#)
            .link(name: "TV") { _ in }
        let page = try await session.tracks(favorites: false)
        let song = try XCTUnwrap(page.items.first)
        let levels = try await session.loudness(song.id).filling(song.loudness)
        XCTAssertEqual(calls.last?.url?.absoluteString, server + "/api/v3/library/tracks/one/loudness")
        XCTAssertEqual(calls.last?.value(forHTTPHeaderField: "Authorization"), "Bearer test")
        XCTAssertEqual(levels.factor(.off), 1)
        XCTAssertEqual(levels.factor(.track), 1.25, accuracy: 0.00001)
        XCTAssertEqual(levels.factor(.album), 0.5, accuracy: 0.00001)
        XCTAssertEqual(try JSONDecoder().decode(Track.self, from: JSONEncoder().encode(song)), song)
        let old = #"{"id":"one","title":"Song","artistName":"Artist","albumTitle":"A","albumId":"abc"}"#
        XCTAssertEqual(try JSONDecoder().decode(Track.self, from: Data(old.utf8)).loudness, Loudness())
    }
}

extension ClientTests {
    func testQueueRadioResolvesExactFileAndExcludesSameRecording() async throws {
        let page = """
        {"items":[{"id":"different","title":"One","album_id":"a","artist_name":"Other","album_title":"Album","genre":"pop"},
        {"id":"first","title":"One","album_id":"a","artist_name":"A","album_title":"Album",
         "artist_mbid":"af682d99-45aa-45cc-94bd-951af04f0cdf","recording_mbid":"5e23baec-7626-4d0f-a73a-5a41d51ceb74"}]}
        """
        let result = """
        {"tracks":[{"local_file_id":"first","in_library":true},
                   {"local_file_id":"copy","in_library":true,"recording_mbid":"5E23BAEC-7626-4D0F-A73A-5A41D51CEB74"},
                   {"local_file_id":"external","in_library":false},{"local_file_id":"new","in_library":true},
                   {"local_file_id":"new","in_library":true}]}
        """
        let session = try await fixture(providers, challenge, token, page, result).link(name: "TV") { _ in }
        let first = Track(id: "first", title: "One", artistName: "A", albumId: "a", albumTitle: "Album")
        let tracks = try await session.autoplay([first])
        XCTAssertEqual(tracks.map(\.id), ["new"])
        let request = try XCTUnwrap(calls.last)
        XCTAssertEqual(request.url?.absoluteString, server + "/api/v3/discover/radio/plan")
        let plan = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(request.httpBody)) as? Row)
        XCTAssertEqual(plan.text("mode"), "library")
        XCTAssertEqual(plan.text("seed_type"), "items")
        XCTAssertEqual(plan.rows("items").first?.text("artist_name"), "A")
        XCTAssertTrue(calls[3].url!.absoluteString.contains("limit=100"))
        XCTAssertEqual(plan.rows("station_tracks").first?.text("local_track_id"), "first")
        XCTAssertEqual(plan.rows("station_tracks").first?.text("recording_mbid"), "5e23baec-7626-4d0f-a73a-5a41d51ceb74")
        XCTAssertEqual(plan["exclude_recording_mbids"] as? [String], ["5e23baec-7626-4d0f-a73a-5a41d51ceb74"])
    }

    func testRecentRadioHistoryIsBoundedAndLateArrivalsAreRemoved() async throws {
        func song(_ id: Int) -> Track {
            var song = Track(id: "id" + String(id), title: "Title", artistName: "Band", albumId: "a", albumTitle: "Album")
            song.seed = RadioSeed(["artist_mbid": "af682d99-45aa-45cc-94bd-951af04f0cdf",
                                   "recording_mbid": String(format: "00000000-0000-0000-0000-%012x", id)])
            return song
        }
        let queue = (1...502).map(song)
        let result = """
        {"tracks":[{"local_file_id":"other","in_library":true,"recording_mbid":"00000000-0000-0000-0000-000000000001"},
          {"local_file_id":"id503","in_library":true},{"local_file_id":"copy","in_library":true,
           "recording_mbid":"00000000-0000-0000-0000-0000000001f8"},{"local_file_id":"fresh","in_library":true}]}
        """
        let api = try await fixture(providers, challenge, token, result).link(name: "TV") { _ in }
        let suggestions = QueueSuggestions(try await api.autoplay(queue))
        let data = try XCTUnwrap(calls.last?.httpBody)
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? Row)
        XCTAssertEqual(body.rows("station_tracks").count, 500)
        XCTAssertEqual(body.rows("station_tracks").first?.text("local_track_id"), "id3")
        XCTAssertEqual(body.rows("station_tracks").last?.text("local_track_id"), "id502")
        XCTAssertEqual((body["exclude_recording_mbids"] as? [String])?.count, 500)
        XCTAssertEqual(body.rows("items").count, 25)
        XCTAssertEqual(suggestions.tracks.map(\.id), ["id503", "copy", "fresh"])
        XCTAssertEqual(suggestions.available(in: queue + [song(503), song(504)]).map(\.id), ["fresh"])
        XCTAssertTrue(suggestions.available(in: []).isEmpty)
    }

    func testUnknownPlaylistFileUsesArtistScopeAndNeverGuessesFromTitle() async throws {
        let result = #"{"items":[{"id":"other","title":"One","album_id":"a","artist_name":"Other","album_title":"Album","genre":"pop"}]}"#
        let api = try await fixture(providers, challenge, token, result).link(name: "TV") { _ in }
        var first = Track(id: "first", title: "One", artistName: "A", albumId: "", albumTitle: "")
        first.artistId = "artist"
        let songs = try await api.autoplay([first])
        XCTAssertTrue(songs.isEmpty)
        XCTAssertEqual(calls.count, 4)
        XCTAssertEqual(calls.last?.httpMethod, "GET")
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("artist_id=artist"))
        XCTAssertFalse(calls.last!.url!.absoluteString.contains("album_id="))
    }

    func testRadioFallbackAndStorage() throws {
        var track = Track(id: "one", title: "Song", artistName: "A", albumId: "a", albumTitle: "Album")
        track.seed = RadioSeed(["artist_mbid": "../invalid", "genre": " Jazz "])
        XCTAssertEqual(radioPlan([track])?.text("seed_id"), "Jazz")
        XCTAssertEqual(try JSONDecoder().decode(Track.self, from: JSONEncoder().encode(track)), track)
        track.seed = RadioSeed(["release_group_mbid": "af682d99-45aa-45cc-94bd-951af04f0cdf", "genre": "Rock"])
        XCTAssertEqual(radioPlan([track])?.text("seed_type"), "album")
    }
}

extension ClientTests {
    func testHomeUsesLocalAlbumsAndGroupsOptionalRequests() async throws {
        let session = try await fixture(providers, challenge, token, """
{"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{"source":"local","type":"tracks","items":[
{"kind":"track","local_album_id":"a","album_name":"One"},{"kind":"track","local_album_id":"a","album_name":"One"},
{"kind":"track","musicbrainz_id":"mb","album_name":"Missing"}]}}},
{"key":"library_albums","content":{"shape":"shelf","shelf":{"items":[{"kind":"album","local_id":"b","title":"Two"}]}}}]}
""", """
{"sections":[{"key":"from_your_shelves","content":{"shape":"own_shelves","own_shelves":{
"played_a_lot":[{"album":{"local_id":"c","title":"Three"}}],"never_played":[{"album":{"local_id":"d","title":"Four"}}]}}},
{"key":"fresh_releases","content":{"shape":"new_releases","new_releases":{"releases":[
{"album":{"local_id":"e","title":"Five"}},{"album":{"in_library":false,"title":"Missing"}}]}}}]}
""", """
{"items":[{"id":"f","title":"Six","artist_name":"Band","album_title":"Sixth","album_id":"sixth"}]}
""").link(name: "TV") { _ in }
        let rows = try await session.homePicks([.played, .neverPlayed, .libraryAlbums, .rediscover, .newReleases, .favorites])
        XCTAssertTrue(rows.unavailable.isEmpty)
        XCTAssertEqual(rows.picks.map { $0.pin.key }, ["a", "d", "b", "c", "e", "f"])
        XCTAssertEqual(rows.picks.last?.pin.directTrack?.albumId, "sixth")
        XCTAssertEqual(calls.count, 6)
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("favorites=true") == true)
    }
}

extension ClientTests {
    func testArtistScopesAndCursor() async throws {
        let page = #"{"items":[]}"#
        let session = try await fixture(providers, challenge, token, page, page).link(name: "TV") { _ in }
        _ = try await BrowseSource(.artists).load(session, layout: HomeLayout())
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("scope=album_artists") == true)
        let source = BrowseSource(.artists, query: "A+B", artistScope: .contributors)
        _ = try await source.load(session, layout: HomeLayout(), cursor: "second")
        let url = try XCTUnwrap(calls.last?.url?.absoluteString)
        XCTAssertTrue(url.contains("scope=contributors"))
        XCTAssertTrue(url.contains("after=second"))
        XCTAssertTrue(url.contains("q=A%2BB"))
    }
}

extension ClientTests {
    func testTrackFilterSurvivesShufflePagingAndQueueRestore() async throws {
        let page = #"{"items":[{"id":"song","title":"One","album_id":"a","artist_name":"Artist","album_title":"Album"}],"next":"random+x"}"#
        let session = try await fixture(providers, challenge, token, page, page, #"{"items":[]}"#, page).link(name: "TV") { _ in }
        var filter = TrackFilter()
        filter.favorites = true
        filter.rating = 3
        filter.atMost = true
        filter.encoding = .lossless
        filter.sort = .plays
        filter.descending = true
        let source = BrowseSource(.tracks, query: "group", filter: filter)
        _ = try await source.load(session, layout: HomeLayout())
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("sort=server_plays&order=desc") == true)
        let (songs, next) = try await source.shuffled(session)
        let state = QueueSnapshot(tracks: songs, index: 0, offsetMs: 75, repeatMode: 0, next: next)
        let data = try XCTUnwrap(state.encoded())
        let resumed = try XCTUnwrap(QueueSnapshot.decode(data)?.next)
        XCTAssertEqual(resumed.filter, filter)
        _ = try await resumed.load(session)
        let url = try XCTUnwrap(calls.last?.url?.absoluteString)
        for value in ["sort=random","q=group","after=random%2Bx","rating=3","rating_mode=at_most","formats=flac,alac,wav,ape,wv","format_mode=with","favorites=true"] {
            XCTAssertTrue(url.contains(value), value)
        }
        XCTAssertFalse(url.contains("order="))
        XCTAssertEqual(url.components(separatedBy: "sort=").count, 2)
        var old = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        var cursor = try XCTUnwrap(old["next"] as? [String: Any])
        cursor.removeValue(forKey: "filter")
        old["next"] = cursor
        let legacy = try XCTUnwrap(QueueSnapshot.decode(JSONSerialization.data(withJSONObject: old))?.next)
        XCTAssertNil(legacy.filter)
        _ = try await BrowseSource(.tracks, detail: Pin(.album, "a", "A"), filter: filter).load(session, layout: HomeLayout())
        XCTAssertFalse(calls.last?.url?.absoluteString.contains("rating=") == true)
        XCTAssertFalse(calls.last?.url?.absoluteString.contains("formats=") == true)
    }

    func testHomeTrackFiltersUseSeparateQueriesAndRespectOrder() async throws {
        let page = #"{"items":[{"id":"song","title":"One","album_id":"a","artist_name":"Artist","album_title":"Album"}]}"#
        let session = try await fixture(providers, challenge, token, page, page).link(name: "TV") { _ in }
        let shelves = try await session.homePicks([.rated, .shuffle, .rated])
        XCTAssertEqual(shelves.picks.map(\.shelf), ["Four stars and up","Library shuffle"])
        XCTAssertTrue(calls[3].url?.absoluteString.contains("rating=4&rating_mode=at_least") == true)
        XCTAssertTrue(calls[3].url?.absoluteString.contains("sort=date_added") == true)
        XCTAssertTrue(calls[4].url?.absoluteString.contains("sort=random") == true)
        XCTAssertFalse(calls[4].url?.absoluteString.contains("rating=") == true)
    }
}

extension ClientTests {
    func testLibraryMixFiltersSeedsAndReplansFromPinnedDefinition() async throws {
        let band = UUID().uuidString.lowercased()
        let album = UUID().uuidString.lowercased()
        let client = try fixture(providers, challenge, token, """
        {"items":[{"name":"No ID"},{"name":"Various Artists","artist_mbid":"89ad4ac3-39f7-470e-963a-56509c546377"},
          {"name":"Band","artist_mbid":"\(band)"},{"name":"Other","artist_mbid":"\(band)"}],"next":"p+2"}
        """, """
        {"items":[{"title":"Record","artist_mbid":"\(band)","artist_name":"Band","release_group_mbid":"\(album)"}]}
        """, """
        {"tracks":[{"track_name":"Local","in_library":true,"local_file_id":"1"},
                   {"in_library":false,"local_file_id":"2"},{"in_library":true,"local_file_id":"1"}]}
        """)
        let session = try await client.link(name: "TV") { _ in }
        let artists = try await session.mixSeeds(.artists, query: " A & B ", after: "p+1")
        let params = URLComponents(url: try XCTUnwrap(calls.last?.url), resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertEqual(params?.first { $0.name == "q" }?.value, "A & B")
        XCTAssertEqual(params?.first { $0.name == "after" }?.value, "p+1")
        XCTAssertEqual(artists.next, "p+2")
        XCTAssertEqual(artists.seeds.map(\.id), [band])
        let records = try await session.mixSeeds(.albums, query: "Record")
        let mix = LibraryMix(title: "Road", mode: .albums, seeds: records.seeds)
        var layout = HomeLayout()
        layout.saveMix(mix)
        layout.toggle(mix.pin)
        let source = BrowseSource(.home, detail: mix.pin)
        let page = try await source.load(session, layout: layout)
        XCTAssertEqual(page.tracks.map(\.id), ["1"])
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? [String: Any]
        XCTAssertEqual(body?["mode"] as? String, "library")
        XCTAssertEqual(body?["count"] as? Int, 25)
        XCTAssertEqual(body?["seed_type"] as? String, "items")
        let items = body?["items"] as? [[String: String]]
        XCTAssertEqual(items?.first?["album_mbid"], album)
        XCTAssertEqual(items?.first?["artist_mbid"], band)
        XCTAssertEqual(items?.first?["album_name"], "Record")
        layout.removeMix(mix)
        do { _ = try await source.load(session, layout: layout); XCTFail("Removed mix played") }
        catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 6)
    }
}

extension ClientTests {
    func testArtistProfileAndReleasesAreSeparateFromPlayablePages() async throws {
        let id = UUID().uuidString.lowercased()
        let album = #"{"items":[{"id":"1","artist_name":"Others","title":"Collection"}],"next":"p2"}"#
        let client = try fixture(providers, challenge, token,
            #"{"id":"a","artist_mbid":"\#(id)","track_count":3,"album_count":0}"#,
            #"{"tags":["pop"," pop ","soul"],"country":"US"}"#, #"{"description":" Biography "}"#,
            album, """
            {"items":[{"id":"guest","album_id":"1","title":"Song","album_title":"Collection","artist_name":"Singer"},
                {"id":"other","album_id":"wrong","title":"Wrong","album_title":"Elsewhere","artist_name":"Singer"}],"next":"t2"}
            """, #"{"items":[{"id":"guest","album_id":"1","title":"Song","album_title":"Collection","artist_name":"Singer"}]}"#,
            album, """
            {"similar_artists":[{"name":"Remote"},{"name":"Self","local_id":"a"},
            {"name":"Local","local_id":"b"},{"name":"Local copy","local_id":"b"}]}
            """)
        let session = try await client.link(name: "TV") { _ in }
        let artist = Pin(.artist, "a", "Singer", radioID: id)
        let profile = try await session.artistProfile(artist)
        XCTAssertEqual(profile.summary, "US · 0 albums · 3 tracks")
        XCTAssertEqual(profile.biography, "Biography")
        XCTAssertEqual(profile.tags, ["pop", "soul"])
        XCTAssertEqual(profile.radio?.key, "artist:" + id)
        let source = BrowseSource(.home, detail: artist, artistSection: .appearances)
        let page = try await source.load(session, layout: HomeLayout())
        XCTAssertEqual(page.picks.first?.pin.title, "Collection")
        XCTAssertTrue(calls[6].url?.path.hasSuffix("/library/artists/a/appearances") == true)
        XCTAssertTrue(calls[6].url?.absoluteString.contains("limit=6") == true)
        XCTAssertEqual(page.next, "p2")
        XCTAssertEqual(page.tracks.map { $0.id }, ["guest"])
        let request = try XCTUnwrap(calls.last?.url?.absoluteString)
        for field in ["after=t2", "artist_id=a", "album_id=1"] { XCTAssertTrue(request.contains(field)) }
        XCTAssertNil(source.continuation(page.next))
        do { _ = try await source.shuffled(session); XCTFail("Shuffled an album cursor") }
        catch DNError.invalidResponse {}
        _ = try await BrowseSource(.home, detail: artist, artistSection: .albums).load(session, layout: HomeLayout(), cursor: "p1")
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/library/artists/a/albums") == true)
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("after=p1") == true)
        let related = try await BrowseSource(.home, detail: artist, artistSection: .related).load(session, layout: HomeLayout())
        XCTAssertEqual(related.picks.map { $0.pin.key }, ["b"])
    }

    func testArtistPersonalTracksStayScopedWhenShuffledAndPaged() async throws {
        let rows = #"{"items":[{"id":"song","title":"Song","album_id":"r","artist_name":"Artist","album_title":"Record"}],"next":"order"}"#
        let session = try await fixture(providers, challenge, token, rows, rows, #"{"items":[]}"#).link(name: "TV") { _ in }
        let artist = Pin(.artist, "a", "Artist")
        let favorites = BrowseSource(.all, detail: artist, query: "other", artistSection: .favorites)
        _ = try await favorites.load(session, layout: HomeLayout())
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("favorites=true") == true)
        let source = BrowseSource(.all, detail: artist, query: "other", artistSection: .rated)
        let (_, more) = try await source.shuffled(session)
        _ = try await XCTUnwrap(more).load(session)
        let url = try XCTUnwrap(calls.last?.url?.absoluteString)
        for value in ["after=order", "artist_id=a", "sort=random", "rating=1", "rating_mode=at_least"] {
            XCTAssertTrue(url.contains(value))
        }
        XCTAssertFalse(url.contains("favorites="))
        XCTAssertFalse(url.contains("q="))
    }
}

extension ClientTests {
    func testFollowAccountThemeSeparatesResetFromFailedRefresh() async throws {
        let client = try fixture(providers, challenge, token,
            #"{"theme":"midnight","site":{"allow_user_css":false},"custom_css":{"enabled":true,"text":":root{--color-primary:#ace}"}}"#,
            #"{"theme":null,"stored":false}"#, "{}")
        let session = try await client.link(name: "TV") { _ in }
        let start = calls.count
        let preset = try await session.followedTheme(dark: true)
        XCTAssertEqual(preset, .preset(.midnight))
        let reset = try await session.followedTheme(dark: true)
        XCTAssertNil(reset)
        do {
            _ = try await session.followedTheme(dark: true)
            XCTFail("An incomplete response should preserve the last good palette")
        } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count - start, 3)
        XCTAssertTrue(calls.dropFirst(start).allSatisfy { $0.httpMethod == "GET" && $0.url?.path.hasSuffix("/me/appearance") == true })
    }

    func testProfileCopyIsAnExplicitReadWithNoHistoryOrWrite() async throws {
        let client = try fixture(providers, challenge, token,
            #"{"theme":"dark","custom_css":{"enabled":true,"text":":root{--color-primary:#ace}"}}"#,
            #"{"theme":"light","custom_css":{"enabled":false,"text":":root{--color-primary:#000}"}}"#,
            #"{"theme":"system"}"#, "missing")
        let session = try await client.link(name: "TV") { _ in }
        let start = calls.count
        let profile = try await session.profileTheme(dark: false)
        XCTAssertEqual(profile?.resolve(dark: true).accent, 0xaaccee)
        let light = try await session.profileTheme(dark: false)
        XCTAssertEqual(light, .preset(.light))
        let system = try await session.profileTheme(dark: true)
        XCTAssertEqual(system, .preset(.system))
        do {
            _ = try await session.profileTheme(dark: true)
            XCTFail("Expected unsupported server")
        } catch {}
        XCTAssertEqual(calls.count - start, 4)
        XCTAssertTrue(calls.dropFirst(start).allSatisfy { $0.httpMethod == "GET" && $0.url?.path.hasSuffix("/me/appearance") == true })
    }

    func testAlbumMetadataFeedbackAndFlamesUseIndependentIdentifiers() async throws {
        let group = UUID().uuidString.lowercased()
        let a = UUID().uuidString.lowercased()
        let b = UUID().uuidString.lowercased()
        let client = try fixture(providers, challenge, token,
            #"{"id":"album","artist_id":"band","artist_name":"Band","release_group_mbid":"\#(group)","track_count":2,"year":2000}"#,
            "missing", #"{"summary":" Notes ","tags":[{"name":"pop"},"Pop"," rock "]}"#, """
            {"items":[{"id":"tr_a","title":"Song","album_id":"album","album_title":"LP","artist_name":"Band",
                "disc_number":2,"track_number":3,"recording_mbid":"\(a)"},
                {"id":"tr_b","title":"Song B","album_id":"album","album_title":"LP","artist_name":"Band","recording_mbid":"\(b)"}]}
            """, #"{"tracks":{"tr_a":4}}"#, #"{"track_popularity_flames":"off"}"#, #"{"track_popularity_flames":"all"}"#,
            #"{"recordings":{"\#(a)":{"listens":90,"listeners":11},"\#(b)":{"listens":400,"listeners":1}}}"#)
        let session = try await client.link(name: "TV") { _ in }
        let pin = Pin(.album, "album", "LP")
        let profile = try await session.albumProfile(pin)
        XCTAssertEqual(profile.artist?.key, "band")
        XCTAssertEqual(profile.stats, "2000 · 2 tracks")
        let notes = try await session.albumNotes(XCTUnwrap(profile.group))
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/albums/" + group + "/lastfm") == true)
        XCTAssertEqual(notes.summary, "Notes")
        XCTAssertEqual(notes.tags, ["pop", "rock"])
        let rows = try await session.open(pin).items
        XCTAssertEqual(rows.first?.discNumber, 2)
        XCTAssertEqual(rows.first?.trackNumber, 3)
        let stars = try await session.ratings(rows)
        XCTAssertEqual(stars, ["tr_a": 4, "tr_b": 0])
        let off = try await session.albumFlames(rows)
        XCTAssertTrue(off.isEmpty)
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/me/appearance") == true)
        let all = try await session.albumFlames(rows)
        XCTAssertEqual(all, ["tr_a": .standout])
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/albums/track-popularity") == true)
    }

    func testAlbumTiersDistinguishStandoutsFromListenerOutliers() {
        let counts: Row = ["a": ["listens": 80000, "listeners": 12000], "b": ["listens": 90000, "listeners": 100],
                           "c": ["listens": 12, "listeners": 10], "d": ["listens": -1, "listeners": 50000]]
        XCTAssertTrue(popularity(["a"], counts: counts, mode: "all").isEmpty)
        let ids = ["a", "b", "c", "d"]
        XCTAssertEqual(popularity(ids, counts: counts, mode: "standouts"), ["b": .standout])
        XCTAssertEqual(popularity(ids, counts: counts, mode: "all"), ["b": .standout, "a": .widelyPlayed])
    }

    func testRatingLookupsRespectBatchBoundaries() async throws {
        let session = try await fixture(providers, challenge, token, #"{"tracks":{"track_1":2}}"#,
                                        #"{"tracks":{"track_1001":5}}"#).link(name: "TV") { _ in }
        let ratings = try await session.ratings((1...1001).map {
            Track(id: "track_\($0)", title: "", artistName: "", albumId: "", albumTitle: "")
        })
        XCTAssertEqual(calls.count, 5)
        XCTAssertEqual(ratings["track_1"], 2)
        XCTAssertEqual(ratings["track_1000"], 0)
        XCTAssertEqual(ratings["track_1001"], 5)
    }
}

extension ClientTests {
    func testArtistPhotosFallbackToLibraryArtworkOnMissingCover() async throws {
        let id = UUID().uuidString.lowercased()
        let session = try await fixture(providers, challenge, token, "missing", "mosaic", "image").link(name: "TV") { _ in }
        let pin = Pin(.artist, "local", "Artist", radioID: id)
        let mosaic = try await session.artistImage(pin)
        XCTAssertEqual(mosaic, Data("mosaic".utf8))
        XCTAssertTrue(calls[3].url?.path.hasSuffix("/covers/artist/" + id) == true)
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/library/artists/local/artwork") == true)
        let image = try await session.artistImage(pin)
        XCTAssertEqual(image, Data("image".utf8))
        XCTAssertEqual(calls.count, 6)
    }
}

extension ClientTests {
    private var smart: String { #"{"id":"s","name":"Stars","min_rating":3,"track_count":2,"cover_urls":[]}"# }
    func testMatchAnyStaysInsideFavoritesAndSearchWhenSaved() async throws {
        let first = #"{"items":[\#(smartSong("a"))]}"#
        let second = #"{"items":[\#(smartSong("a")),\#(smartSong("b"))]}"#
        let third = #"{"items":[\#(smartSong("c"))]}"#
        let api = try await fixture(providers, challenge, token, first, second, third, first, second, third)
            .link(name: "TV") { _ in }
        var filter = TrackFilter()
        filter.rating = 4
        let source = BrowseSource(.favorites, query: " A + B ", filter: filter, matchAny: true,
                                  conditions: [.genre: "R&B", .from: "1995"])
        let page = try await source.load(api, layout: HomeLayout())
        XCTAssertEqual(page.tracks.map(\.id), ["a", "b", "c"])
        XCTAssertNil(page.next)
        XCTAssertNil(source.continuation("unrelated"))
        do { _ = try await source.shuffled(api); XCTFail() } catch DNError.invalidResponse {}
        let saved = DeviceList(title: "Test", rules: source.playlistRules)
        XCTAssertNil(saved.rules.accountRating)
        XCTAssertEqual(saved.rules.scope, SearchScope(favorites: true, query: "A + B"))
        let restored = try JSONDecoder().decode(DeviceList.self, from: JSONEncoder().encode(saved))
        XCTAssertEqual(restored, saved)
        XCTAssertTrue(restored.valid)
        let replay = try await api.resolveSmart(rules: restored.rules)
        XCTAssertEqual(replay.map(\.id), page.tracks.map(\.id))
        for call in calls.dropFirst(3) {
            let fields = URLComponents(url: try XCTUnwrap(call.url), resolvingAgainstBaseURL: false)?.queryItems ?? []
            XCTAssertTrue(fields.contains(.init(name: "favorites", value: "true")))
            XCTAssertTrue(fields.contains(.init(name: "q", value: "A + B")))
        }
        XCTAssertTrue(calls[3].url!.absoluteString.contains("rating=4"))
        XCTAssertTrue(calls[4].url!.absoluteString.contains("genre=R%26B"))
        XCTAssertFalse(calls[5].url!.absoluteString.contains("rating="))
    }

    func testCombinedFilterPreservesSortHistoryAndSimplePaging() async throws {
        let rows = #"{"items":[\#(smartSong("a", year: 2001)),\#(smartSong("b", year: 1990))],"play_stats":{"a":{"play_count":3},"b":{"play_count":2}}}"#
        let api = try await fixture(providers, challenge, token, rows).link(name: "TV") { _ in }
        var filter = TrackFilter()
        filter.sort = .plays
        filter.descending = true
        let source = BrowseSource(.tracks, filter: filter, conditions: [.minPlays: "2", .from: "2000", .without: "mp3"])
        let page = try await source.load(api, layout: HomeLayout())
        XCTAssertEqual(page.tracks.map(\.id), ["a"])
        let url = try XCTUnwrap(calls.last?.url?.absoluteString)
        for key in ["sort=server_plays", "order=desc", "include_play_stats=true", "format_mode=without", "formats=mp3"] {
            XCTAssertTrue(url.contains(key))
        }
        filter = TrackFilter()
        filter.rating = 4
        let simple = BrowseSource(.tracks, filter: filter, matchAny: true)
        XCTAssertNotNil(simple.continuation("more"))
        XCTAssertEqual(simple.playlistRules.accountRating, 4)
        let invalid = BrowseSource(.tracks, filter: filter, conditions: [.genre: ""])
        do { _ = try await invalid.load(api, layout: HomeLayout()); XCTFail() } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 4)
    }

    private func smartSong(_ id: String, year: Int = 1998) -> String {
        #"{"id":"\#(id)","title":"Song","artist_name":"Band","album_title":"Album","album_id":"a","year":\#(year),"duration_seconds":13.8}"#
    }

    func testSmartShelfKeepsDeviceRowsOnPartialFailure() async throws {
        let list = DeviceList(title: "Local", rules: SmartRules(extras: [.formats: "flac,mp3"]))
        let layout = HomeLayout(smart: [list])
        let session = try await fixture(providers, challenge, token, "[\(smart)]", #"{"error":"unavailable"}"#, "missing")
            .link(name: "TV") { _ in }
        let rows: [HomeShelf] = [.savedMixes, .smart, .smart]
        let items = try await session.homePicks(rows, layout: layout)
        XCTAssertEqual(items.picks.map { $0.pin.kind }, [.localSmart, .smart])
        XCTAssertEqual(calls.count, 4)
        let failure = try await session.homePicks(rows, layout: layout)
        XCTAssertEqual(failure.picks.map { $0.pin }, [list.pin])
        XCTAssertEqual(failure.unavailable, [.smart])
        let legacy = try await session.homePicks(rows, layout: layout)
        XCTAssertTrue(legacy.unavailable.isEmpty)
        XCTAssertEqual(legacy.picks.map { $0.pin }, [list.pin])
    }

    func testSmartEditsRetainConcurrentWebChanges() async throws {
        let changed = smart.replacingOccurrences(of: "Stars", with: "Web")
        let saved = changed.replacingOccurrences(of: "rating\":3", with: "rating\":4")
        let session = try await fixture(providers, challenge, token, "[\(smart)]", changed, saved, saved, "logout")
            .link(name: "TV") { _ in }
        let lists = try await session.accountLists()
        let old = try XCTUnwrap(lists?.first)
        let result = try await session.saveAccountList(old.title, minimum: 4, original: old)
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls[5].httpBody)) as? Row
        XCTAssertEqual(body?.count, 2)
        XCTAssertEqual(body?["name"] as? String, "Web")
        XCTAssertEqual(body?["min_rating"] as? Int, 4)
        XCTAssertEqual(result.minimum, 4)
        try await session.deleteAccountList(result)
        XCTAssertEqual(calls.dropFirst(3).compactMap(\.httpMethod), ["GET", "GET", "PUT", "GET", "DELETE"])
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/smart-playlists/s")
    }

    func testSmartConflictsAndNewFieldsNeverWrite() async throws {
        let changed = smart.replacingOccurrences(of: "Stars", with: "Web")
        let future = smart.dropLast() + #","rules":[]}"#
        let session = try await fixture(providers, challenge, token, "[\(smart)]", changed, changed, String(future), "missing")
            .link(name: "TV") { _ in }
        let lists = try await session.accountLists()
        let old = try XCTUnwrap(lists?.first)
        do { _ = try await session.saveAccountList("Mobile", minimum: 3, original: old); XCTFail() } catch is PlaylistChanged {}
        do { try await session.deleteAccountList(old); XCTFail() } catch is PlaylistChanged {}
        do { _ = try await session.saveAccountList("New", minimum: 3, original: old); XCTFail() } catch is PlaylistChanged {}
        let unsupported = try await session.accountLists()
        XCTAssertNil(unsupported)
        XCTAssertEqual(calls.count, 8)
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testCreateAndOpenSmartPinUsesCorrectCursor() async throws {
        let session = try await fixture(providers, challenge, token, smart,
            #"{"items":[\#(smartSong("a"))],"next_cursor":"x+y/="}"#, #"{"items":[\#(smartSong("b"))]}"#)
            .link(name: "TV") { _ in }
        let pin = try await session.saveAccountList(" Stars ", minimum: 3).pin
        let preview = expectation(description: "First smart playlist page")
        let page = try await BrowseSource(.home, detail: pin).load(session, layout: HomeLayout(pins: [pin]),
            smartPreview: { count, sample in
                XCTAssertEqual(count, 1)
                XCTAssertEqual(sample.map(\.id), ["a"])
                preview.fulfill()
            })
        await fulfillment(of: [preview], timeout: 1)
        XCTAssertEqual(page.tracks.map(\.id), ["a", "b"])
        XCTAssertEqual(page.tracks.last?.durationSeconds, 13.8)
        XCTAssertNil(page.next)
        XCTAssertEqual(calls[3].httpMethod, "POST")
        let url = try XCTUnwrap(calls.last?.url)
        XCTAssertEqual(url.path, "/dn/api/v3/smart-playlists/s/tracks")
        let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        XCTAssertEqual(items.first { $0.name == "cursor" }?.value, "x+y/=")
        XCTAssertFalse(items.contains { $0.name == "after" })
    }

    func testSmartSnapshotRejectsCursorLoopDuplicatesAndEmptyPage() async throws {
        let a = #"{"items":[\#(smartSong("a"))],"next_cursor":"x"}"#
        let b = #"{"items":[\#(smartSong("b"))],"next_cursor":"x"}"#
        let session = try await fixture(providers, challenge, token, a, b, a, a, #"{"items":[],"next_cursor":"x"}"#)
            .link(name: "TV") { _ in }
        for _ in 0..<3 {
            do { _ = try await session.resolveSmart(id: "s"); XCTFail() } catch is PlaylistChanged {}
        }
        XCTAssertEqual(calls.count, 8)
    }

    func testDeviceSmartHistoryAndLibraryFiltersStayScoped() async throws {
        let one = #"{"items":[\#(smartSong("a")),\#(smartSong("b", year: 1990))],"next":"next","play_stats":{}}"#
        let two = #"{"items":[\#(smartSong("c")),\#(smartSong("d"))],"play_stats":{"c":{"play_count":2,"last_played":99000},"d":{"play_count":2,"last_played":1000}}}"#
        let session = try await fixture(providers, challenge, token, one, two, #"{"items":[]}"#).link(name: "TV") { _ in }
        var filter = TrackFilter()
        filter.rating = 4
        filter.favorites = true
        filter.sort = .title
        let rules = SmartRules(filter: filter, extras: [.genre: "R&B", .older: "1", .from: "1995"])
        let songs = try await session.resolveSmart(rules: rules, now: 100000)
        XCTAssertEqual(songs.map(\.id), ["a", "d"])
        let url = try XCTUnwrap(calls[4].url)
        let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        let params = Dictionary(uniqueKeysWithValues: items.map { ($0.name, $0.value ?? "") })
        XCTAssertEqual(params["include_play_stats"], "true")
        XCTAssertEqual(params["favorites"], "true")
        XCTAssertEqual(params["genre"], "R&B")
        XCTAssertEqual(params["after"], "next")
        XCTAssertEqual(params["rating"], "4")
        XCTAssertEqual(params["sort"], "title")
        do { _ = try await session.resolveSmart(rules: rules); XCTFail() } catch DNError.invalidResponse {}
    }

    func testAnyRuleUnionsStreamsWithoutRepeatingSongs() async throws {
        let session = try await fixture(providers, challenge, token, #"{"items":[\#(smartSong("a"))]}"#,
            #"{"items":[\#(smartSong("a")),\#(smartSong("b"))]}"#).link(name: "TV") { _ in }
        var filter = TrackFilter()
        filter.rating = 4
        XCTAssertEqual(SmartRules(filter: filter).accountRating, 4)
        filter.favorites = true
        let rules = SmartRules(filter: filter, any: true)
        XCTAssertNil(rules.accountRating)
        let list = DeviceList(title: "Test", rules: rules)
        let source = BrowseSource(.home, detail: list.pin)
        let page = try await source.load(session, layout: HomeLayout(smart: [list]))
        XCTAssertEqual(page.tracks.map(\.id), ["a", "b"])
        XCTAssertFalse(calls[3].url?.query?.contains("rating") ?? true)
        XCTAssertFalse(calls[4].url?.query?.contains("favorites") ?? true)
        do { _ = try await source.load(session, layout: HomeLayout()); XCTFail() } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 5)
    }
}

extension ClientTests {
    func testLocalCopiesAndReadOnlyCatalogEditions() async throws {
        let release = UUID().uuidString.lowercased()
        let client = try fixture(providers, challenge, token, """
            {"items":[{"id":"current","track_count":1},{"id":"empty","track_count":0},
            {"id":"bad/path","track_count":1},{"id":"alt","track_count":1,"edition_label":" Deluxe ","format":"flac",
            "release_mbid":"\(release)","sample_track_title":"Birds"},{"id":"alt","track_count":2}]}
            """, """
            {"items":[{"release_mbid":"bad/path"},{"release_mbid":"\(release)","title":"Alternate",
            "date":"2010","country":"GB","media_formats":["CD","DVD"],"track_count":2,"is_owned":true,"is_pinned":false}]}
            """, """
            {"selected_release_mbid":"\(release)","tracks":[{"title":"Birds","position":1,"disc_number":1,"length":125001},
            {"title":"Live","position":2,"disc_number":2,"length":null}]}
            """)
        let session = try await client.link(name: "TV") { _ in }
        let pin = Pin(.album, "current", "LP", "Artist")
        let copies = try await session.albumCopies(pin)
        XCTAssertEqual(copies.map(\.pin.key), ["alt"])
        let copy = try XCTUnwrap(copies.first)
        XCTAssertEqual(copy.pin.title, "LP")
        XCTAssertEqual(copy.description, "Deluxe · FLAC · 1 track · Birds")
        let editions = try await session.albumEditions(pin)
        XCTAssertEqual(editions.count, 1)
        let edition = try XCTUnwrap(editions.first)
        XCTAssertEqual(copy.release, edition.release)
        XCTAssertTrue(edition.owned && !edition.pinned)
        XCTAssertEqual(edition.description, "Alternate · 2010 · GB · CD / DVD · 2 tracks")
        let songs = try await session.editionSongs(pin, edition: edition)
        XCTAssertEqual(songs.map(\.number), ["1", "2.2"])
        XCTAssertEqual(songs.map(\.duration), ["2:05", ""])
        XCTAssertTrue(calls.suffix(3).allSatisfy { $0.httpMethod == "GET" })
        XCTAssertEqual(calls.suffix(3).compactMap { $0.url?.path }, ["/dn/api/v3/library/albums/current/copies",
            "/dn/api/v3/albums/current/editions", "/dn/api/v3/albums/current/editions/\(release)/tracks"])
    }

    func testMismatchedEditionNeverPresentsAnotherTrackList() async throws {
        let client = try fixture(providers, challenge, token, #"{"selected_release_mbid":"another","tracks":[]}"#)
        let session = try await client.link(name: "TV") { _ in }
        let pin = Pin(.album, "current", "LP")
        let before = calls.count
        do { _ = try await session.albumCopies(Pin(.album, "..", "LP")); XCTFail() } catch DNError.invalidResponse {}
        for release in ["../other", UUID().uuidString.lowercased()] {
            let edition = AlbumEdition(release: release, description: "CD", owned: false, pinned: false)
            do { _ = try await session.editionSongs(pin, edition: edition); XCTFail() } catch DNError.invalidResponse {}
        }
        XCTAssertEqual(calls.count, before + 1)
    }
}

extension ClientTests {
    func testGroupedPreviewUsesLibraryOrderAndSeparateGenreCursorsInsideFavorites() async throws {
        let first = #"{"items":[\#(smartSong("a")),\#(smartSong("b"))],"next":"main"}"#
        let rock = #"{"items":[\#(smartSong("b"))],"next":"rock"}"#
        let punk = #"{"items":[\#(smartSong("b")),\#(smartSong("c"))]}"#
        let second = #"{"items":[\#(smartSong("c")),\#(smartSong("d"))],"next":"unused"}"#
        let session = try await fixture(providers, challenge, token, first, rock, punk, second,
                                        #"{"items":[\#(smartSong("d"))]}"#).link(name: "TV") { _ in }
        let alternative = SmartRules(any: true, extras: [.genre: "Rock"], groups: [SmartRules(extras: [.genre: "Punk"])])
        var filter = TrackFilter()
        filter.rating = 5
        filter.sort = .added
        filter.descending = true
        let source = BrowseSource(.favorites, query: " Band ", filter: filter, groups: [alternative])
        XCTAssertNil(source.continuation("x"))
        var rules = source.playlistRules
        rules.limit = 2
        let list = DeviceList(title: "Both", rules: rules)
        XCTAssertNil(list.rules.accountRating)
        let saved = try JSONDecoder().decode(DeviceList.self, from: JSONEncoder().encode(list))
        XCTAssertEqual(saved, list)
        XCTAssertTrue(saved.valid)
        let songs = try await session.previewSmart(saved.rules)
        XCTAssertEqual(songs.map(\.id), ["b", "c"])
        XCTAssertEqual(calls.count, 8)
        for request in calls.dropFirst(3) {
            XCTAssertEqual(request.httpMethod, "GET")
            let url = try XCTUnwrap(request.url?.absoluteString)
            for field in ["q=Band","favorites=true","rating=5","sort=date_added","order=desc"] {
                XCTAssertTrue(url.contains(field))
            }
        }
        XCTAssertTrue(calls[4].url!.absoluteString.contains("genre=Rock"))
        XCTAssertTrue(calls[5].url!.absoluteString.contains("genre=Punk"))
        XCTAssertTrue(calls[6].url!.absoluteString.contains("after=main"))
        XCTAssertTrue(calls[7].url!.absoluteString.contains("after=rock"))
    }

    func testSortedAnyAndNestedHistoryKeepTheCorrectBooleanOperator() async throws {
        let rows = #"{"items":[\#(smartSong("a")),\#(smartSong("b", year: 1990)),\#(smartSong("c"))],"play_stats":{"a":{"play_count":2},"b":{"play_count":2}}}"#
        let favorites = #"{"items":[\#(smartSong("c"))]}"#
        let api = try await fixture(providers, challenge, token, rows, favorites, rows, favorites).link(name: "TV") { _ in }
        var filter = TrackFilter()
        filter.favorites = true
        filter.sort = .artist
        let top = SmartRules(filter: filter, any: true, extras: [.minPlays: "2", .from: "1995"])
        let flat = try await api.resolveSmart(rules: top)
        XCTAssertEqual(flat.map(\.id), ["a","b","c"])
        let grouped = SmartRules(filter: filter, any: true, groups: [SmartRules(extras: top.extras)])
        let nested = try await api.resolveSmart(rules: grouped)
        XCTAssertEqual(nested.map(\.id), ["a","c"])
        XCTAssertTrue(calls[3].url!.absoluteString.contains("include_play_stats=true"))
        XCTAssertFalse(calls[4].url!.absoluteString.contains("include_play_stats"))
    }

    func testLosslessAndFormatExclusionCannotOverwriteOneAnother() async throws {
        let rows = #"{"items":[\#(smartSong("a")),\#(smartSong("b"))]}"#
        let api = try await fixture(providers, challenge, token, rows, rows, #"{"items":[\#(smartSong("b"))]}"#)
            .link(name: "TV") { _ in }
        var filter = TrackFilter()
        filter.encoding = .lossless
        let songs = try await api.resolveSmart(rules: SmartRules(filter: filter, extras: [.without: "wav"]))
        XCTAssertEqual(songs.map(\.id), ["b"])
        XCTAssertTrue(calls[4].url!.absoluteString.contains("format_mode=with"))
        XCTAssertTrue(calls[5].url!.absoluteString.contains("format_mode=without"))
    }

    func testDivergentGroupSnapshotFailsInsteadOfReplacingDownloads() async throws {
        func page(_ id: String, _ total: Int) -> String { #"{"items":[\#(smartSong(id))],"total":\#(total)}"# }
        let api = try await fixture(providers, challenge, token, page("a",1), page("x",1), page("a",1), page("a",1), page("a",2))
            .link(name: "TV") { _ in }
        let rules = SmartRules(any: true, groups: ["Rock","Punk"].map { SmartRules(extras: [.genre: $0]) })
        for _ in 0..<2 {
            do { _ = try await api.resolveSmart(rules: rules, automatic: true); XCTFail() } catch is PlaylistChanged {}
        }
        XCTAssertEqual(calls.count, 8)
    }

    func testGroupValidationAndAccountCopyProtectLegacyRules() throws {
        var filter = TrackFilter()
        filter.rating = 4
        let minimum = SmartRules(filter: filter)
        XCTAssertEqual(minimum.accountRating, 4)
        XCTAssertEqual(minimum.version, 1)
        XCTAssertNil(SmartRules(filter: filter, limit: 5).accountRating)
        XCTAssertFalse(SmartRules(filter: filter, limit: 0).valid)
        XCTAssertFalse(SmartRules(filter: filter, limit: 10001).valid)
        XCTAssertFalse(SmartRules(groups: [SmartRules(filter: filter, limit: 3)]).valid)
        XCTAssertFalse(SmartRules(filter: filter, groups: [SmartRules()]).valid)
        XCTAssertFalse(SmartRules(groups: Array(repeating: minimum, count: 128)).valid)
        var deep = minimum
        for _ in 0..<7 { deep = SmartRules(groups: [deep]) }
        XCTAssertTrue(deep.valid)
        XCTAssertFalse(SmartRules(groups: [deep]).valid)
        let data = try JSONEncoder().encode(DeviceList(title: "Deep", rules: deep))
        let old = String(decoding: data, as: UTF8.self).replacingOccurrences(of: #""version":3"#, with: #""version":1"#)
        XCTAssertFalse(try JSONDecoder().decode(DeviceList.self, from: Data(old.utf8)).valid)
    }

    func testEarlierPinnedLimitOnlyPlaylistKeepsItsOrderAcrossRestart() async throws {
        let raw = #"""
        {"pins":[{"kind":"smart","id":"smart-ab000000-0000-0000-0000-000000000001","title":"Newest"}],"mixes":[],
        "smartLists":[{"id":"smart-ab000000-0000-0000-0000-000000000001","name":"Newest","limit":2,"sort":"date_added","order":"desc","rules":{"match":"all","rules":[]}}]}
        """#
        let empty = HomeLayout()
        let rows = ["c", "b", "a"].map { smartSong($0) }.joined(separator: ",")
        let page = #"{"items":[\#(rows)],"next":"unused"}"#
        let api = try await fixture(providers, challenge, token, page, page).link(name: "TV") { _ in }
        for mode in ["all", "any"] {
            let review = try EarlierPins(raw: raw.replacingOccurrences(of: "all", with: mode), draft: empty)
            let restored = review.addingPlaylists(to: empty)
            let data = try JSONEncoder().encode(restored.smart)
            let saved = try XCTUnwrap(JSONDecoder().decode([DeviceList].self, from: data).first)
            XCTAssertTrue(saved.valid)
            XCTAssertEqual(restored.pins, [saved.pin])
            XCTAssertEqual(saved.rules.limit, 2)
            XCTAssertNil(saved.rules.accountRules)
            XCTAssertEqual(saved.rules.any, mode == "any")
            let before = calls.count
            let songs = try await api.resolveSmart(rules: saved.rules)
            XCTAssertEqual(songs.map(\.id), ["c", "b"])
            XCTAssertEqual(calls.count, before + 1)
            let url = try XCTUnwrap(calls.last?.url?.absoluteString)
            XCTAssertTrue(url.contains("sort=date_added"))
            XCTAssertTrue(url.contains("order=desc"))
        }
        XCTAssertFalse(SmartRules().valid)
        for bad in [raw.replacingOccurrences(of: "[]}}", with: #"[{"match":"all","rules":[]}]}}"#),
                    raw.replacingOccurrences(of: "[]}}", with: #"[{"field":"future","op":"is","value":"a"}]}}"#),
                    raw.replacingOccurrences(of: ":2,", with: ":0,")] {
            let invalid = try EarlierPins(raw: bad, draft: empty)
            XCTAssertTrue(invalid.addingPlaylists(to: empty).pins.isEmpty)
        }
    }

    func testPreviewStopsAtTenAndNeverEditsTheSource() async throws {
        let rows = (1...12).map { smartSong("t" + String($0)) }.joined(separator: ",")
        let api = try await fixture(providers, challenge, token, #"{"items":[\#(rows)],"next":"more"}"#).link(name: "TV") { _ in }
        var filter = TrackFilter()
        filter.rating = 4
        let list = DeviceList(title: "Stars", rules: SmartRules(filter: filter))
        let sample = try await api.previewSmart(list.rules)
        XCTAssertEqual(sample.count, 10)
        XCTAssertNil(list.rules.limit)
        XCTAssertEqual(calls.count, 4)
        XCTAssertEqual(calls.last?.httpMethod, "GET")
    }
}

extension ClientTests {
    func testNegativeMembershipAndExactStarsUsePositiveDnQueries() async throws {
        func page(_ ids: String...) -> String { #"{"items":[\#(ids.map { smartSong($0) }.joined(separator: ","))]}"# }
        let api = try await fixture(providers, challenge, token, page("a","b","c","d"), page("a","b"), page("c"),
                                    page("a","b","c","d"), page("a","b"), page("b","c")).link(name: "TV") { _ in }
        let excluded = SmartRules(extras: [.notGenre: "Pop", .notFavorite: "true"])
        let first = try await api.resolveSmart(rules: excluded)
        XCTAssertEqual(first.map(\.id), ["d"])
        XCTAssertTrue(calls[4].url!.absoluteString.contains("genre=Pop"))
        XCTAssertTrue(calls[5].url!.absoluteString.contains("favorites=true"))
        let exact = SmartRules(any: true, extras: [.exactRating: "4", .year: "2000"])
        let second = try await api.resolveSmart(rules: exact)
        XCTAssertEqual(second.map(\.id), ["b"])
        XCTAssertTrue(calls[7].url!.absoluteString.contains("rating_mode=at_least"))
        XCTAssertTrue(calls[8].url!.absoluteString.contains("rating_mode=at_most"))
        XCTAssertNil(exact.accountRating)
        XCTAssertFalse(calls[6].url!.absoluteString.contains("include_play_stats"))
    }

    func testExactPlayCountRequiresHistoryAndIncludesNeverPlayed() async throws {
        let rows = #"{"items":[\#(smartSong("a")),\#(smartSong("b"))],"play_stats":{"a":{"play_count":2}}}"#
        let api = try await fixture(providers, challenge, token, rows).link(name: "TV") { _ in }
        let matches = try await api.resolveSmart(rules: SmartRules(extras: [.plays: "0"]))
        XCTAssertEqual(matches.map(\.id), ["b"])
        XCTAssertTrue(calls.last?.url?.absoluteString.contains("include_play_stats=true") == true)
    }
}

extension ClientTests {
    func testSectionSearchCarriesFavoriteSortAcrossQueuePages() async throws {
        let api = try await fixture(providers, challenge, token, #"{"items":[\#(smartSong("a"))],"next":"more"}"#,
                                    #"{"items":[\#(smartSong("b"))]}"#).link(name: "TV") { _ in }
        var filter = TrackFilter()
        filter.rating = 3
        filter.sort = .title
        filter.descending = true
        var row = try XCTUnwrap(FilteredSection(fromSource: BrowseSource(.favorites, query: " Band ", filter: filter)))
        row.name = "Songs"
        var display = ShelfDisplay(suggested: "library.tracks")
        display.preview = false
        row.library?.display = display
        let hidden = try await api.filterSample(row, onHome: true, tv: true)
        let heading = try await api.filterSample(row, onHome: false, tv: false)
        XCTAssertNil(hidden)
        XCTAssertNil(heading)
        XCTAssertEqual(calls.count, 3)
        row.home = SectionSlot()
        let sample = try await api.filterSample(row, onHome: true, tv: true)
        let queue = try await XCTUnwrap(sample).playback(api, index: 0)
        let next = try await XCTUnwrap(queue.2).load(api)
        XCTAssertEqual(next.items.first?.id, "b")
        for call in calls.dropFirst(3) {
            for term in ["favorites=true", "q=Band", "order=desc", "rating=3"] {
                XCTAssertTrue(call.url!.absoluteString.contains(term), term)
            }
        }
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("after=more"))
    }

    func testCollectionSectionsCarryScopeAndPageFilters() async throws {
        var artist = FilteredSection()
        artist.name = "Guests"
        artist.kind = .artists
        artist.scope = .contributors
        artist.order = .albums
        artist.query = "Band"
        var album = FilteredSection()
        album.name = "Stars"
        album.kind = .albums
        album.order = .year
        var filter = TrackFilter()
        filter.favorites = true
        filter.rating = 4
        album.rules = SmartRules(filter: filter, extras: [.without: "mp3"])
        let api = try await fixture(providers, challenge, token,
            #"{"items":[{"id":"a","name":"Band","track_count":2}]}"#, #"{"items":[],"next":"second"}"#,
            #"{"items":[{"id":"b","title":"A","artist_name":"Band"}]}"#).link(name: "TV") { _ in }
        let sample = try await api.filterSample(artist, onHome: false, tv: false)
        XCTAssertEqual(sample?.picks.count, 1)
        XCTAssertTrue(calls[3].url!.absoluteString.contains("scope=contributors"))
        XCTAssertTrue(calls[3].url!.absoluteString.contains("sort=album_count"))
        let source = album.source(onHome: false)
        let page = try await source.load(api, layout: HomeLayout())
        let second = try await source.load(api, layout: HomeLayout(), cursor: page.next)
        XCTAssertEqual(second.picks.count, 1)
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("after=second"))
        for call in calls.dropFirst(4) {
            for term in ["favorites=true", "rating=4", "formats=mp3", "format_mode=without", "sort=year"] {
                XCTAssertTrue(call.url!.absoluteString.contains(term), term)
            }
        }
    }

    func testSectionResolvesSelectedSongByIdentityAfterLibraryChanges() async throws {
        func page(_ ids: String...) -> String { #"{"items":[\#(ids.map { smartSong($0) }.joined(separator: ","))]}"# }
        let api = try await fixture(providers, challenge, token, page("a","b"), page("b","a","c"), page("b"))
            .link(name: "TV") { _ in }
        var section = FilteredSection()
        section.name = "Nineties"
        section.rules = SmartRules(extras: [.from: "1995"])
        var display = ShelfDisplay(suggested: "library.tracks")
        display.setRows(1)
        section.library?.display = display
        let result = try await api.filterSample(section, onHome: false, tv: false)
        let sample = try XCTUnwrap(result)
        XCTAssertEqual(sample.picks.count, 1)
        XCTAssertEqual(calls.count, 4)
        let queue = try await sample.playback(api, index: 0)
        XCTAssertEqual(queue.1, 1)
        XCTAssertEqual(queue.0.count, 3)
        do { _ = try await sample.playback(api, index: 0); XCTFail() } catch is PlaylistChanged {}
    }
}

extension ClientTests {
    func testSectionDownloadsFollowRenamesAndKeepFilesForUnavailableFilters() async throws {
        var row = FilteredSection()
        row.name = "Old"
        row.query = "Band"
        row.favoritesOnly = true
        let source = try XCTUnwrap(DownloadCollection(row))
        var old = DownloadIndex()
        old.policy.sources = [source]
        old.excluded = ["b"]
        old.members[source.id] = ["local"]
        let disk = try JSONDecoder().decode(DownloadIndex.self, from: JSONEncoder().encode(old))
        let api = try await fixture(providers, challenge, token,
            #"{"items":[\#(smartSong("a")),\#(smartSong("b"))],"total":2}"#).link(name: "TV") { _ in }
        let missing = try await api.downloadPlan(disk, lists: [])
        XCTAssertTrue(missing.incomplete)
        XCTAssertEqual(old.members, missing.index.members)
        XCTAssertEqual(calls.count, 3)
        row.name = "My stars"
        row.rules.filter.rating = 4
        let plan = try await api.downloadPlan(disk, lists: [], filters: [row])
        XCTAssertEqual(plan.index.policy.sources.first?.name, "My stars")
        XCTAssertEqual(plan.index.members[source.id], ["a","b"])
        XCTAssertEqual(plan.wanted.map(\.id), ["a"])
        for term in ["q=Band", "favorites=true", "rating=4"] {
            XCTAssertTrue(calls.last!.url!.absoluteString.contains(term), term)
        }
    }

    func testArtistFilterDownloadsExpandAllPagesAndDeduplicateSharedSongs() async throws {
        var row = FilteredSection()
        row.name = "Guests"
        row.kind = .artists
        row.scope = .contributors
        let source = try XCTUnwrap(DownloadCollection(row))
        var index = DownloadIndex()
        index.policy.sources = [source]
        let api = try await fixture(providers, challenge, token,
            #"{"items":[{"id":"x","name":"First"}],"total":2,"next":"second"}"#,
            #"{"items":[{"id":"y","name":"Second"}],"total":2}"#,
            #"{"items":[\#(smartSong("a"))],"total":1}"#,
            #"{"items":[\#(smartSong("a")),\#(smartSong("b"))],"total":2}"#).link(name: "TV") { _ in }
        let plan = try await api.downloadPlan(index, lists: [], filters: [row])
        XCTAssertEqual(plan.index.members[source.id], ["a","b"])
        let restored = try JSONDecoder().decode(DownloadIndex.self, from: JSONEncoder().encode(plan.index))
        func result(_ index: DownloadIndex) throws -> FilteredDownloads {
            try XCTUnwrap(DownloadedLibrary(plan.wanted, index: index, feedback: FeedbackLedger()).filtered(row))
        }
        let files = try result(restored)
        XCTAssertEqual(files.songs().map(\.id), ["a","b"])
        XCTAssertEqual(files.preview(5).map { $0.pin.title }, ["First","Second"])
        XCTAssertEqual(files.grouped?.picks.map { $0.tracks.map(\.id) }, [["a"], ["a","b"]])
        var changed = restored
        changed.excluded = ["a"]
        let remaining = try XCTUnwrap(result(changed).preview(1).first)
        XCTAssertEqual(remaining.pin.key, "y")
        XCTAssertEqual(remaining.tracks.map(\.id), ["b"])
        changed = restored
        changed.members[source.id] = ["a"]
        XCTAssertNil(try result(changed).grouped)
        changed = restored
        changed.groups = nil
        let compact = try JSONDecoder().decode(DownloadIndex.self,
            from: restored.encodedForStorage(limit: changed.encodedForStorage().count))
        XCTAssertEqual(compact, changed)
        XCTAssertNil(try result(compact).grouped)
        XCTAssertThrowsError(try restored.encodedForStorage(limit: 1))
        XCTAssertTrue(restored.editing(DownloadPolicy()).groups?.isEmpty == true)
        for (i, term) in ["scope=contributors", "after=second", "artist_id=x", "artist_id=y"].enumerated() {
            XCTAssertTrue(calls[3+i].url!.absoluteString.contains(term), term)
        }
    }

    func testAlbumFilterKeepsOnlyDownloadedMembersInServerOrder() async throws {
        var row = FilteredSection()
        row.name = "Records"
        row.kind = .albums
        var index = DownloadIndex()
        index.policy.sources = [try XCTUnwrap(DownloadCollection(row))]
        let api = try await fixture(providers, challenge, token,
            #"{"items":[{"id":"a","title":"A","artist_name":"Band"}],"total":1}"#,
            #"{"items":[\#(smartSong("two")),\#(smartSong("one"))],"total":2}"#).link(name: "TV") { _ in }
        let plan = try await api.downloadPlan(index, lists: [], filters: [row])
        let disk = DownloadedLibrary(Array(plan.wanted.reversed()), index: plan.index, feedback: FeedbackLedger())
        let album = try XCTUnwrap(disk.filtered(row)?.preview(1).first)
        XCTAssertEqual(album.pin.kind, .album)
        XCTAssertEqual(album.tracks.map(\.id), ["two","one"])
        let partial = DownloadedLibrary(Array(plan.wanted.prefix(1)), index: plan.index, feedback: FeedbackLedger())
        XCTAssertEqual(partial.filtered(row)?.preview(1).first?.tracks.map(\.id), ["two"])
        row.kind = .artists
        XCTAssertNil(disk.filtered(row)?.grouped)
    }

    func testIncompleteOrUnboundedAlbumExpansionCannotPruneFiles() async throws {
        var row = FilteredSection()
        row.name = "Albums"
        row.kind = .albums
        let source = try XCTUnwrap(DownloadCollection(row))
        var old = DownloadIndex()
        old.policy.sources = [source]
        old.members[source.id] = ["local"]
        let api = try await fixture(providers, challenge, token, #"{"items":[],"total":101}"#, #"{"items":[],"total":1}"#,
            #"{"items":[{"id":"b","title":"A","artist_name":"Band"}],"total":1}"#,
            #"{"items":[\#(smartSong("a"))],"total":1}"#).link(name: "TV") { _ in }
        func plan() async throws { _ = try await api.downloadPlan(old, lists: [], filters: [row]) }
        do { try await plan(); XCTFail() } catch is SmartLimit {}
        do { try await plan(); XCTFail() } catch is PlaylistChanged {}
        do { try await plan(); XCTFail() } catch is PlaylistChanged {}
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("album_id=b"))
        XCTAssertEqual(old.members[source.id], ["local"])
    }
}

extension ClientTests {
    private var modern: String { #"{"version":"v3.4.0+release.1"}"# }
    private var legacy: String { #"{"version":"3.2.1"}"# }
    private var linkedHistory: String { #"{"listenbrainz":true}"# }
    private var freshHistory: String { #"{"state":null,"plays":12,"imported_listens":0}"# }
    private var currentHistory: String { #"{"state":"current","plays":12,"imported_listens":140,"source":"export","account":"tester","last_synced_at":123}"# }
    private var forgotten: String { #"{"state":"forgotten","plays":12,"imported_listens":0}"# }

    private var pickSet: String { #"{"status":"ready","set":{"picks":[{"album":{"title":"New","artist_name":"Artist","musicbrainz_id":"11111111-1111-4111-8111-111111111111","in_library":false}},{"album":{"title":"Other","musicbrainz_id":"22222222-2222-4222-8222-222222222222"}}]}}"# }

    func testWeeklyPickEventsAreScopedAndRetriedOnlyOnFreshView() async throws {
        let api = try await fixture(providers, challenge, token, pickSet, "conflict", "logout", "logout", "logout",
                                    "logout", "logout").link(name: "TV") { _ in }
        let week = try await api.weekly(.week)
        let pick = try XCTUnwrap(week.albums.first)
        XCTAssertEqual(pick.group, pick.detailsItem?.group)
        XCTAssertEqual(pick.detailsItem?.requestable, false)
        let row: Row = ["album": ["title":"Other","musicbrainz_id":pick.group ?? ""]]
        await api.reportOpened(try XCTUnwrap(WeeklyAlbum(row, tab: .further)))
        await api.reportShown(try XCTUnwrap(WeeklyAlbum(["album":["title":"No ID"]], tab: .week)))
        for _ in 0..<3 { try await api.reportPick(pick, event: .shown, today: 123) }
        for _ in 0..<2 { await api.reportOpened(pick) }
        try await api.reportSample(pick)
        try await api.reportPick(pick, event: .shown, today: 124)
        let events = try calls.dropFirst(4).map { call -> String in
            XCTAssertEqual(call.url?.path, "/dn/api/v3/discover/picks/events")
            XCTAssertEqual(call.httpMethod, "POST")
            let body = try JSONSerialization.jsonObject(with: XCTUnwrap(call.httpBody)) as? Row
            XCTAssertEqual(body?["release_group_mbid"] as? String, pick.group)
            return try XCTUnwrap(body?["event"] as? String)
        }
        XCTAssertEqual(events, ["shown","shown","opened","opened","sampled","shown"])
    }

    func testWeeklyVisibilityAndForgetReset() async throws {
        let api = try await fixture(providers, challenge, token, pickSet, "logout", modern, currentHistory,
                                    modern, currentHistory, "logout", modern, forgotten, linkedHistory, "logout")
            .link(name: "TV") { _ in }
        let page = try await api.weekly(.week)
        let album = try XCTUnwrap(page.albums.first)
        XCTAssertFalse(album.isShown(active: false, area: 100, visibleArea: 100))
        XCTAssertFalse(album.isShown(active: true, area: 100, visibleArea: 49))
        XCTAssertFalse(album.isShown(active: true, area: 0, visibleArea: 0))
        XCTAssertTrue(album.isShown(active: true, area: 100, visibleArea: 50))
        await api.reportShown(album)
        let history = try await api.discoverHistory()
        _ = try await api.forgetDiscoverHistory(XCTUnwrap(history))
        await api.reportShown(album)
        XCTAssertEqual(calls.filter { $0.url?.path.hasSuffix("/picks/events") == true }.count, 2)
    }

    func testUnsupportedObservationsStopAfterOneRealEvent() async throws {
        let api = try await fixture(providers, challenge, token, pickSet, "missing").link(name: "TV") { _ in }
        let page = try await api.weekly(.week)
        for row in page.albums { await api.reportShown(row) }
        await api.reportOpened(try XCTUnwrap(page.albums.last))
        XCTAssertEqual(calls.count, 5)
    }

    func testHistoryOfferNeverStartsAnExportOnLegacyOrUnlinkedServers() async throws {
        for version in ["3.2.10","3.3.0-beta.4","unknown","3.3","3.3.0foo"] { XCTAssertFalse(supportsHistoryOptIn(version)) }
        XCTAssertTrue(supportsHistoryOptIn("3.3.0"))
        let api = try await fixture(providers, challenge, token, legacy, "missing", modern, #"{"listenbrainz":false}"#,
                                    legacy, legacy, currentHistory).link(name: "TV") { _ in }
        for _ in 0..<3 {
            let show = try await api.offerHistoryImport()
            XCTAssertFalse(show)
        }
        do { _ = try await api.discoverHistory(); XCTFail() } catch is HistoryConsentRequired {}
        XCTAssertTrue(calls.allSatisfy { !$0.url!.path.hasSuffix("listening-history") })
        let allowed = try await api.discoverHistory(allowLegacy: true)
        XCTAssertEqual(allowed?.history.importedListens, 140)
        XCTAssertEqual(api.historyUploadPage?.absoluteString, "https://music.example/dn/profile#scrobbling")
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testDiscoverShowsOnlyLiveImportsOrTheResultOfThisVisit() async throws {
        let failed = #"{"state":"failed","plays":12,"imported_listens":0}"#
        let active = #"{"state":"exporting","plays":12,"imported_listens":0}"#
        let api = try await fixture(providers, challenge, token, modern, linkedHistory, active,
                                    modern, linkedHistory, currentHistory, modern, linkedHistory, currentHistory,
                                    modern, linkedHistory, failed, modern, linkedHistory, failed,
                                    modern, linkedHistory, forgotten).link(name: "TV") { _ in }
        var notices = [HistoryPrompt?]()
        for following in [false, true, false, true, false, true] {
            notices.append(try await api.discoverImportPrompt(following: following))
        }
        XCTAssertEqual(notices, [.progress(.exporting), .progress(.current), nil, .progress(.failed), nil, nil])
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testHistoryImportRequiresOptInAndRechecksTheCurrentListener() async throws {
        let api = try await fixture(providers, challenge, token, modern, linkedHistory, freshHistory, modern, freshHistory, linkedHistory,
                                    modern, freshHistory, linkedHistory, #"{"state":"pending","plays":12,"imported_listens":0}"#,
                                    modern, currentHistory).link(name: "TV") { _ in }
        let show = try await api.offerHistoryImport()
        XCTAssertTrue(show)
        let snapshot = try await api.discoverHistory()
        let status = try XCTUnwrap(snapshot)
        XCTAssertTrue(status.canImport)
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
        let started = try await api.startHistoryImport(status)
        XCTAssertTrue(started.history.state?.active == true)
        XCTAssertEqual(calls.last?.httpMethod, "POST")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/me/listening-history/import")
        do { _ = try await api.startHistoryImport(status); XCTFail() } catch is AnswerChanged {}
        XCTAssertEqual(calls.dropFirst(3).filter { $0.httpMethod != "GET" }.count, 1)
    }

    func testHistoryForgetChecksForWebChangesAndVerifiesRemoval() async throws {
        let api = try await fixture(providers, challenge, token, modern, currentHistory, modern,
            currentHistory.replacingOccurrences(of: "140", with: "141"), modern, currentHistory, "logout", modern, forgotten,
            linkedHistory, modern, forgotten, linkedHistory, "conflict").link(name: "TV") { _ in }
        let snapshot = try await api.discoverHistory()
        let original = try XCTUnwrap(snapshot)
        XCTAssertFalse(original.canImport)
        do { _ = try await api.forgetDiscoverHistory(original); XCTFail() } catch is AnswerChanged {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
        let saved = try await api.forgetDiscoverHistory(original)
        XCTAssertEqual(saved.history.state, .forgotten)
        XCTAssertEqual(saved.history.importedListens, 0)
        XCTAssertEqual(saved.history.plays, 12)
        XCTAssertEqual(calls.filter { $0.httpMethod == "DELETE" }.map { $0.url!.path }, ["/dn/api/v3/discover/history"])
        do { _ = try await api.startHistoryImport(saved); XCTFail() } catch is AnswerChanged {}
    }

    func testInvalidHistoryAndUnverifiedDeleteNeverReportSuccess() async throws {
        let api = try await fixture(providers, challenge, token, modern, "missing", modern, #"{"plays":0,"imported_listens":0}"#,
                                    modern, currentHistory, modern, currentHistory, "logout", modern, currentHistory)
            .link(name: "TV") { _ in }
        let unsupported = try await api.discoverHistory()
        XCTAssertNil(unsupported)
        do { _ = try await api.discoverHistory(); XCTFail() } catch DNError.invalidResponse {}
        let snapshot = try await api.discoverHistory()
        let original = try XCTUnwrap(snapshot)
        do { _ = try await api.forgetDiscoverHistory(original); XCTFail() } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.filter { $0.httpMethod == "DELETE" }.count, 1)
    }
}
