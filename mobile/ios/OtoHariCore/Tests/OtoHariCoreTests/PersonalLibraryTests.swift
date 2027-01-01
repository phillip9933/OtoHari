import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class PersonalLibraryTests: XCTestCase {
    private var calls = [URLRequest]()
    private let me = #"{"id":"listener","role":"user","library_mode":"own","adds_need_approval":true}"#
    private let album = #"{"id":"album","place":"on_server"}"#
    private let song = Track(id: "t", title: "T", artistName: "A", albumId: "a", albumTitle: "First")
    private func session(_ replies: String...) throws -> DroppedNeedle.LibrarySession {
        let client = try DroppedNeedle(address: "https://example.org/music", clientID: "otohari", fetch: { request, _ in
            self.calls.append(request)
            guard self.calls.count <= replies.count else { throw DNError.invalidResponse }
            let body = replies[self.calls.count - 1]
            return Reply(status: body.isEmpty ? 204 : 200, data: Data(body.utf8))
        }, now: { 0 }, wait: { _ in })
        return DroppedNeedle.LibrarySession(client: client, token: "test", device: "Phone")
    }
    private func body() throws -> Row {
        try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row)
    }

    func testPartialAlbumKeepsServerSongsVisibleButOutOfPlayback() async throws {
        let rows = """
        {"items":[{"id":"t","album_id":"a","title":"T","artist_name":"A","album_title":"First","place":"yours"},
            {"id":"s","album_id":"a","title":"S","artist_name":"A","album_title":"First","place":"on_server"}]}
        """
        let api = try session(me.replacingOccurrences(of: "user", with: "admin"),
                              #"{"id":"a","track_count":2,"mine_track_count":1,"place":"yours"}"#, rows)
        _ = try await api.refreshAccess()
        let pin = Pin(.album, "a", "First")
        let profile = try await api.albumProfile(pin)
        XCTAssertEqual(profile.mineTrackCount, 1)
        let tracks = try await api.tracks(favorites: false, source: pin).items
        XCTAssertEqual(tracks.map(\.id), ["t", "s"])
        XCTAssertEqual(tracks.albumPlayback(partial: true, serverView: true), tracks)
        XCTAssertEqual(tracks.albumPlayback(partial: true).map(\.id), ["t"])
        XCTAssertEqual(tracks.albumPlayback(partial: false).map(\.id), ["t"])
        XCTAssertTrue(Array(tracks.dropFirst()).albumPlayback(partial: true).isEmpty)
        XCTAssertEqual([song].albumPlayback(partial: false), [song])
    }

    func testRestrictedAlbumRowsKeepOnlyPermittedSongsAndNeverAskForServerView() async throws {
        let rows = """
        {"items":[{"id":"t","album_id":"a","title":"T","artist_name":"A","album_title":"First","place":"yours"},
            {"id":"s","album_id":"a","title":"S","artist_name":"A","album_title":"First","place":"on_server"},
            {"id":"u","album_id":"a","title":"U","artist_name":"A","album_title":"First","place":"waiting"}]}
        """
        let api = try session(me, rows)
        _ = try await api.refreshAccess()
        let tracks = try await api.tracks(favorites: false, source: Pin(.album, "a", "First")).items
        XCTAssertEqual(tracks.map(\.id), ["t"])
        XCTAssertFalse(calls.last!.url!.absoluteString.contains("view="))
    }

    func testCancelWithoutHoldingsAndCompleteAnAlbumWithoutDeletingAnythingElse() async throws {
        let admin = me.replacingOccurrences(of: "user", with: "admin")
        let waiting = album.replacingOccurrences(of: "on_server", with: "waiting")
        let part = #"{"id":"album","place":"yours","mine_track_count":2}"#
        let api = try session(admin, admin, waiting, #"{"removed":[]}"#, admin, part, #"{"albums":[\#(part)]}"#, admin, part)
        let permissions = try await api.refreshAccess()
        let access = try XCTUnwrap(permissions)
        let cancellation = try await api.updateAlbum("album", before: .waiting, access: access)
        XCTAssertNil(cancellation.undo)
        let result = try await api.updateAlbum("album", before: .yours, access: access, completingPart: 2)
        XCTAssertEqual(result.place, .yours)
        XCTAssertEqual(calls.last?.httpMethod, "POST")
        do {
            _ = try await api.updateAlbum("album", before: .yours, access: access, completingPart: 1)
            XCTFail("Expected part to have changed")
        } catch is RequestChanged {}
        XCTAssertEqual(calls.filter { $0.httpMethod == "DELETE" }.count, 1)
    }

    @MainActor
    func testAlbumContinuationKeepsScopeAcrossAnEmptyPageAndQueueRestore() async throws {
        let empty = #"{"items":[{"id":"s","album_id":"a","title":"S","artist_name":"A","album_title":"First","place":"on_server"}],"next":"p3"}"#
        let mixed = """
        {"items":[{"id":"t","album_id":"a","title":"T","artist_name":"A","album_title":"First","place":"yours"},
            {"id":"u","album_id":"a","title":"U","artist_name":"A","album_title":"First","place":"on_server"}]}
        """
        let api = try session(me.replacingOccurrences(of: "user", with: "admin"), empty, mixed, mixed)
        _ = try await api.refreshAccess()
        let original = QueueContinuation(cursor: "p2", favorites: false, recent: false, source: Pin(.album, "a", "First"))
        var owned = song
        owned.membership = .yours
        let snapshot = QueueSnapshot(tracks: [owned], index: 0, offsetMs: 0, repeatMode: 0, next: original.forAlbum(partial: true))
        let restored = try XCTUnwrap(QueueSnapshot.decode(XCTUnwrap(snapshot.encoded())))
        XCTAssertEqual(snapshot, restored)
        let next = try XCTUnwrap(restored.next)
        let page = try await next.upcomingPage(current: { [] }) { try await $0.load(api) }
        XCTAssertEqual(page.additions.map(\.id), ["t"])
        XCTAssertNil(page.next)
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("after=p3"))
        let full = try await original.load(api)
        XCTAssertEqual(full.items.map(\.id), ["t", "u"])
    }

    func testSongChangesAreScopedAndRecheckPlace() async throws {
        let admin = me.replacingOccurrences(of: "user", with: "admin")
        let yours = #"{"id":"t","place":"yours"}"#
        let server = #"{"id":"t","place":"on_server"}"#
        let api = try session(admin, admin, server, #"{"tracks":[\#(yours)]}"#,
                              admin, yours, #"{"tracks":[\#(server)]}"#, admin, server)
        let permissions = try await api.refreshAccess()
        let access = try XCTUnwrap(permissions)
        let added = try await api.changeTrack("t", before: .server, access: access)
        XCTAssertEqual(added, .yours)
        XCTAssertEqual(calls.last?.httpMethod, "POST")
        XCTAssertEqual(try body()["track_ids"] as? [String], ["t"])
        let removed = try await api.changeTrack("t", before: .yours, access: access)
        XCTAssertEqual(removed, .server)
        XCTAssertEqual(calls.last?.httpMethod, "DELETE")
        XCTAssertTrue(calls.last!.url!.path.hasSuffix("/me/library/tracks"))
        do {
            _ = try await api.changeTrack("t", before: .yours, access: access)
            XCTFail("Stale removal")
        } catch is RequestChanged {}
        XCTAssertEqual(calls.last?.httpMethod, "GET")
    }

    func testRestoreUsesExactRemovedPartAndLegacyDeleteStillWorks() async throws {
        let admin = me.replacingOccurrences(of: "user", with: "admin")
        let yours = album.replacingOccurrences(of: "on_server", with: "yours")
        let receipt = #"{"removed":[{"album_id":"album","whole":false,"track_ids":["t"]}]}"#
        let api = try session(admin, admin, yours, receipt, admin, #"{"id":"album","title":"First","place":"on_server"}"#,
                              #"{"albums":[\#(yours)]}"#, admin, yours, "")
        let permissions = try await api.refreshAccess()
        let access = try XCTUnwrap(permissions)
        let result = try await api.updateAlbum("album", before: .yours, access: access)
        try await api.restoreAlbums(XCTUnwrap(result.undo))
        XCTAssertTrue(calls.last!.url!.path.hasSuffix("/me/library/restore"))
        let item = try XCTUnwrap((body()["albums"] as? [Row])?.first)
        XCTAssertEqual(item["whole"] as? Bool, false)
        XCTAssertEqual(item["track_ids"] as? [String], ["t"])
        let legacy = try await api.updateAlbum("album", before: .yours, access: access)
        XCTAssertNil(legacy.undo)
    }

    func testSharedRemovalNeedsExplicitAdministratorConfirmationForSameRevision() async throws {
        let client = try DroppedNeedle(address: "https://example.org/music", clientID: "otohari", fetch: { request, _ in
            self.calls.append(request)
            if request.url?.lastPathComponent == "me" {
                return Reply(status: 200, data: Data(#"{"id":"admin","role":"admin"}"#.utf8))
            }
            if request.httpMethod == "GET" {
                let revision = self.calls.count == 5 ? 2 : 1
                return Reply(status: 200, data: Data(#"{"id":"t","row_revision":\#(revision)}"#.utf8))
            }
            if request.url?.query?.contains("for_everyone=true") == true { return Reply(status: 204, data: Data()) }
            return Reply(status: 409, data: Data(#"{"error":{"code":"OTHERS_HAVE_IT"}}"#.utf8))
        }, now: { 0 }, wait: { _ in })
        let api = DroppedNeedle.LibrarySession(client: client, token: "test", device: "Phone")
        do {
            _ = try await api.removeLibraryTrack(song)
            XCTFail("Expected an admin conflict")
        } catch let confirmation as SharedRemoval {
            XCTAssertTrue(confirmation.canConfirm)
            do {
                _ = try await api.removeLibraryTrack(song, confirmation: confirmation)
                XCTFail("Changed revision")
            } catch is RequestChanged {}
            _ = try await api.removeLibraryTrack(song, confirmation: confirmation)
            do {
                _ = try await api.removeLibraryTrack(song, confirmation: confirmation)
                XCTFail("Reused confirmation")
            } catch is RequestChanged {}
        }
        let deletes = calls.filter { $0.httpMethod == "DELETE" }
        XCTAssertEqual(deletes.count, 2)
        XCTAssertFalse(deletes.first!.url!.absoluteString.contains("for_everyone"))
        XCTAssertTrue(deletes.last!.url!.absoluteString.contains("for_everyone=true"))
    }

    func testMetadataUsesServerScopeForExactIdsOnlyOnPersonalLibraryServers() async throws {
        let hit = #"{"items":[{"id":"t","favorite":true}]}"#
        let miss = #"{"items":[{"id":"other","favorite":false}]}"#
        let api = try session(hit, me, miss, miss, hit)
        let old = try await api.favoriteStatus(song)
        XCTAssertEqual(old, true)
        XCTAssertFalse(calls.last!.url!.absoluteString.contains("view="))
        _ = try await api.refreshAccess()
        let shared = try await api.favoriteStatus(song)
        XCTAssertEqual(shared, true)
        XCTAssertEqual(calls.count, 5)
        XCTAssertTrue(calls.dropFirst(2).allSatisfy { $0.url!.absoluteString.contains("view=server") })
    }

    func testPendingSearchHitCannotPlayWithMissingOrOutdatedProfile() async throws {
        let result = """
        {"artists":[],"albums":[],"tracks":[{"kind":"track","title":"T","id":"t",
        "in_library":true,"place":"waiting","local_album_id":"a","track":{"album_id":"a"}}]}
        """
        let api = try session(result, me.replacingOccurrences(of: "user", with: "admin"), result)
        let first = try await api.librarySearch("T")
        XCTAssertEqual(first.picks.first?.pin.key, "a")
        _ = try await api.refreshAccess()
        let second = try await api.librarySearch("T")
        XCTAssertTrue(second.tracks.isEmpty)
    }

    func testScopedViewsAndOlderServer() async throws {
        let page = #"{"items":[]}"#
        let api = try session(#"{"id":"old","role":"user"}"#, page, me, page)
        let access = try await api.refreshAccess()
        XCTAssertNil(access)
        let warning = try await api.otherCopies("p", songs: [song], recording: nil)
        XCTAssertNil(warning)
        _ = try await BrowseSource(.albums).load(api, layout: HomeLayout())
        XCTAssertFalse(calls.last!.url!.absoluteString.contains("view="))
        _ = try await api.refreshAccess()
        _ = try await BrowseSource(.albums, albumView: .others).load(api, layout: HomeLayout(), cursor: "page2")
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("view=not_mine"))
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("after=page2"))
        do { _ = try await BrowseSource(.albums, albumView: .nobody).load(api, layout: HomeLayout()); XCTFail() }
        catch DNError.denied {}
        XCTAssertEqual(calls.count, 4)
    }

    func testScopedTracksKeepViewAndSeparateApprovalAlbumsWhenPaging() async throws {
        let page = """
        {"items":[{"id":"a","album_id":"one","title":"Play","artist_name":"A","album_title":"First","place":"yours"},
        {"id":"b","album_id":"two","title":"Ask","artist_name":"A","album_title":"Second","place":"waiting"}],"next":"after1"}
        """
        let api = try session(me, #"{"items":[]}"#, page, #"{"items":[]}"#)
        _ = try await api.refreshAccess()
        _ = try await BrowseSource(.artists, albumView: .others).load(api, layout: HomeLayout())
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("view=not_mine"))
        let source = BrowseSource(.tracks, account: AccountRules(), albumView: .server).withSort(LibrarySort(.album))
        let rows = try await source.load(api, layout: HomeLayout(), cursor: "before", visibleTracks: [])
        XCTAssertEqual(rows.tracks.map { $0.id }, ["a"])
        XCTAssertEqual(rows.picks.map { $0.pin.key }, ["two"])
        XCTAssertNil(source.accountPlaylist)
        let more = try XCTUnwrap(source.continuation(rows.next))
        _ = try await more.load(api)
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("after=after1"))
        for call in calls.suffix(2) {
            XCTAssertTrue(call.url!.absoluteString.contains("view=server"))
            XCTAssertTrue(call.url!.absoluteString.contains("sort=album"))
            XCTAssertTrue(call.url!.absoluteString.contains("rule_group="))
        }
    }

    func testAdvancedScopeFollowsPagesAndExclusionsBeforeApprovals() async throws {
        let first = """
        {"items":[
          {"id":"a","album_id":"one","title":"A","artist_name":"A","album_title":"First","place":"yours"},
          {"id":"b","album_id":"skip","title":"B","artist_name":"A","album_title":"Skip","place":"waiting"}],"next":"page2"}
        """
        let favorites = #"{"items":[{"id":"b","album_id":"skip","title":"B","artist_name":"A","album_title":"Skip"}]}"#
        let last = """
        {"items":[
          {"id":"c","album_id":"two","title":"C","artist_name":"A","album_title":"Second","place":"waiting"},
          {"id":"d","album_id":"two","title":"D","artist_name":"A","album_title":"Second","place":"waiting"},
          {"id":"e","album_id":"three","title":"E","artist_name":"A","album_title":"Third","place":"on_server"}]}
        """
        let api = try session(me, first, favorites, last)
        let source = BrowseSource(.tracks, conditions: [.notFavorite: "true"], albumView: .server)
        XCTAssertTrue(source.supportsCollection)
        do { _ = try await source.load(api, layout: HomeLayout()); XCTFail() } catch DNError.denied {}
        _ = try await api.refreshAccess()
        var forbidden = source
        forbidden.albumView = .nobody
        do { _ = try await forbidden.load(api, layout: HomeLayout()); XCTFail() } catch DNError.denied {}
        XCTAssertEqual(calls.count, 1)
        let rows = try await source.load(api, layout: HomeLayout())
        XCTAssertEqual(rows.tracks.map { $0.id }, ["a"])
        XCTAssertEqual(rows.picks.map { $0.pin.key }, ["two", "three"])
        XCTAssertEqual(calls.count, 4)
        XCTAssertTrue(calls.dropFirst().allSatisfy { $0.url!.absoluteString.contains("view=server") })
        XCTAssertTrue(calls[2].url!.absoluteString.contains("favorites=true"))
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("after=page2"))
    }

    func testDeviceSavesCannotDropCollectionOrAccountRules() {
        let mine = BrowseSource(.tracks, query: "music")
        XCTAssertNotNil(mine.devicePlaylist)
        XCTAssertNotNil(FilteredSection(fromSource: mine))
        for source in [BrowseSource(.tracks, query: "music", albumView: .server),
                       BrowseSource(.tracks, query: "music", account: AccountRules()),
                       BrowseSource(.albums, query: "music", albumView: .others),
                       BrowseSource(.artists, query: "music", albumView: .nobody)] {
            XCTAssertNil(source.devicePlaylist)
            XCTAssertNil(FilteredSection(fromSource: source))
        }
    }

    func testWeeklyPicksSeparateOpeningFromPlayingAndRespectProfileChanges() async throws {
        let picks = """
        {"status":"ready","set":{"picks":[
          {"album":{"title":"One","local_id":"one","in_library":true,"place":"yours"}},
          {"album":{"title":"Two","local_id":"two","in_library":true,"place":"waiting"}},
          {"album":{"title":"Three","local_id":"three","in_library":true,"place":"on_server"}},
          {"state":"arrived","album":{"title":"Gone","local_id":"old","in_library":true,"place":"not_held",
          "musicbrainz_id":"de305d54-75b4-431b-adb2-eb6b9e546014"}}]}}
        """
        let api = try session(me.replacingOccurrences(of: "user", with: "admin"), picks, me, picks)
        _ = try await api.refreshAccess()
        let first = try await api.weekly(.week).albums
        XCTAssertEqual(first.map { $0.playable }, [true, false, true, false])
        _ = try await api.refreshAccess()
        do { _ = try await api.weeklyTracks(first[2]); XCTFail() } catch DNError.denied {}
        let current = try await api.weekly(.week).albums
        XCTAssertEqual(current.map { $0.playable }, [true, false, false, false])
        XCTAssertEqual(current[1].status, "Waiting for approval")
        XCTAssertEqual(current[2].status, "On the server")
        let pin = try await api.weeklyPin(current[1], forPlayback: false)
        XCTAssertEqual(pin.key, "two")
        do { _ = try await api.weeklyTracks(current[1]); XCTFail() } catch DNError.denied {}
        XCTAssertFalse(current[3].canOpen)
        XCTAssertEqual(calls.count, 4)
    }

    func testSharingRechecksWebConflicts() async throws {
        let flag = #"{"enabled":false}"#
        let api = try session(me, flag, #"{"conflicts":1}"#, flag, #"{"conflicts":2}"#)
        _ = try await api.refreshAccess()
        let review = try await api.reviewSharing()
        XCTAssertEqual(review.conflicts, 1)
        do { _ = try await api.changeSharing(review); XCTFail() } catch is RequestChanged {}
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
    }

    func testLegacyAndPermissions() throws {
        var row = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(me.utf8)) as? Row)
        row["display_name"] = "Test"
        XCTAssertTrue(try AccountProfile(row: row, scope: UUID()).libraryAccess?.restricted == true)
        XCTAssertNil(try AccountProfile(row: ["id": "old", "display_name": "Test"], scope: UUID()).libraryAccess)
        XCTAssertNil(LibraryAccess(["id":"old","role":"admin"]))
        for role in ["user", "trusted", "admin"] {
            let access = try XCTUnwrap(LibraryAccess(["id":"u", "role":role, "library_mode":"own", "adds_need_approval":true]))
            XCTAssertEqual(access.direct(.server), role != "user")
            XCTAssertFalse(access.direct(.waiting))
            XCTAssertTrue(access.direct(.yours))
            XCTAssertEqual(access.views.contains(.nobody), role == "admin")
        }
        XCTAssertEqual(AlbumPlace.waiting.receipt("Imported"), "Waiting for approval")
    }

    func testAskCancelAndConcurrentApproval() async throws {
        let waiting = album.replacingOccurrences(of: "on_server", with: "waiting")
        let api = try session(me, me, album, "{\"albums\":[\(waiting)]}", me, waiting, "", me,
                              album.replacingOccurrences(of: "on_server", with: "yours"))
        let viewer = try await api.refreshAccess()
        let access = try XCTUnwrap(viewer)
        let answer = try await api.changeAlbum("album", before: .server, access: access)
        XCTAssertEqual(answer, .waiting)
        XCTAssertEqual(calls.last?.url?.path, "/music/api/v3/me/library/albums")
        XCTAssertEqual(calls.last?.httpMethod, "POST")
        XCTAssertEqual(try body()["album_ids"] as? [String], ["album"])
        let cancelled = try await api.changeAlbum("album", before: .waiting, access: access)
        XCTAssertEqual(cancelled, .server)
        XCTAssertEqual(calls.last?.httpMethod, "DELETE")
        XCTAssertEqual(try body()["album_ids"] as? [String], ["album"])
        do { _ = try await api.changeAlbum("album", before: .waiting, access: access); XCTFail() }
        catch is RequestChanged {}
        XCTAssertEqual(calls.filter { $0.httpMethod == "DELETE" }.count, 1)
    }

    func testLibraryApprovalUsesLocalIds() async throws {
        let admin = me.replacingOccurrences(of: "user", with: "admin")
        let cards = """
        {"cards":[],"library_adds":[{"id":"adds:b","user_id":"b","created_at":"now","requester_name":"B","waiting":2,
        "items":[{"album_id":"one","title":"First","artist_name":"A","asked_at":"now"},
                 {"album_id":"two","title":"Second","artist_name":"A","asked_at":"later"}]}]}
        """
        let api = try session(admin, "{}", cards, admin, "{}", cards, #"{"approved":1,"rejected":1,"skipped":0}"#)
        let list = try await api.playlistApprovals()
        try await api.decidePlaylist(XCTUnwrap(list.first), approved: ["one"])
        XCTAssertEqual(calls.last?.url?.path, "/music/api/v3/requests/approvals/library-adds/b/decide")
        XCTAssertEqual(try body()["approve_ids"] as? [String], ["one"])
        XCTAssertEqual(try body()["reject_ids"] as? [String], ["two"])
    }

    func testRestrictedSearchAndScopedWarning() async throws {
        let result = """
        {"artists":[],"albums":[{"kind":"album","id":"a","title":"First","in_library":true,"place":"on_server"}],
        "tracks":[{"kind":"track","title":"T","id":"t","in_library":true,"place":"waiting","track":{"album_id":"a"}}]}
        """
        let api = try session(me, result, #"{"membership":{},"other_copies":{"0":[{"playlist_id":"p","album_title":"Other"}]}}"#)
        _ = try await api.refreshAccess()
        let page = try await api.librarySearch("T")
        XCTAssertTrue(page.tracks.isEmpty)
        XCTAssertEqual(page.picks.first?.pin.detail, "On the server")
        let warning = try await api.otherCopies("p", songs: [song], recording: nil)
        XCTAssertEqual(warning?.indexes, [0])
        XCTAssertEqual((try body()["tracks"] as? [Row])?.first?.text("local_track_id"), "t")
    }

    func testRandomPreviewAsksDNToShuffleFilteredSongsBeforeApplyingTheLimit() async throws {
        let api = try session(#"{"items":[]}"#)
        let draft = AccountRules(rules: [RuleField.lossless.rule()], limit: 3, playlistOrder: .random)
        _ = try await api.previewAccount(draft)
        let url = try XCTUnwrap(calls.last?.url)
        let query = try XCTUnwrap(URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems)
        XCTAssertEqual(query.first { $0.name == "sort" }?.value, "random")
        XCTAssertEqual(query.first { $0.name == "limit" }?.value, "3")
        let encoded = try XCTUnwrap(query.first { $0.name == "rule_group" }?.value)
        let fields = try JSONSerialization.jsonObject(with: Data(encoded.utf8)) as? Row
        XCTAssertEqual((fields?["rules"] as? [Row])?.first?["field"] as? String, "lossless")
    }

    func testDNNormalizationAndPlaylistOnlyOrder() async throws {
        let normalized = """
        {"id":"mix","name":"Quiet","revision":2,"sort":"play_count","order":"desc","limit":5,
         "rule_group":{"match":"any","rules":[{"field":"duration","op":"at_most","value":240},{"field":"lossless","value":true}]}}
        """
        let api = try session(#"{"items":[]}"#, normalized)
        let leaves = [AccountRule(.duration, "at_most", "240"), RuleField.lossless.rule()]
        var draft = AccountRules(rules: [], descending: true, limit: 5, groups: [.init(rules: leaves, any: true)], playlistOrder: .plays)
        _ = try await api.previewAccount(draft)
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("sort=title"))
        let key = UUID()
        let result = try await api.saveAccountList("Quiet", rules: draft, createKey: key)
        XCTAssertEqual(try body()["sort"] as? String, "play_count")
        XCTAssertEqual(try body()["idempotency_key"] as? String, key.uuidString)
        XCTAssertEqual(try (body()["rule_group"] as? Row)?["groups"].flatMap { $0 as? [Row] }?.count, 1)
        draft.rules = leaves
        draft.any = true
        draft.groups = []
        XCTAssertEqual(result.definition, draft)
    }

    func testMixedMatchesAcrossBatchesStayScopedToTheDestination() async throws {
        let api = try session(me, #"{"membership":{"0":["p"],"1":["other"]},"other_copies":{"0":[{"playlist_id":"p"}],"99":[{"playlist_id":"p"}]}}"#,
                              #"{"membership":{"0":["p"],"1":["other"]}}"#)
        _ = try await api.refreshAccess()
        let tracks = (0..<102).map { Track(id: "s\($0)", title: "T", artistName: "A", albumId: "a", albumTitle: "First") }
        let warning = try await api.otherCopies("p", songs: tracks, recording: nil)
        XCTAssertEqual(warning?.indexes, [0, 99, 100])
        XCTAssertThrowsError(try CopyWarning.parse([:], count: 1, playlist: "p", membership: ["1": ["p"]]))
    }

    func testRateAllVerifiedCopies() async throws {
        let copies = """
        {"recording_mbid":"de305d54-75b4-431b-adb2-eb6b9e546014","sharing":false,
         "copies":[{"this_copy":true,"track":{"id":"t","title":"T","album_id":"a","artist_name":"A","album_title":"First"}},
         {"this_copy":false,"track":{"id":"s","title":"T","album_id":"b","artist_name":"A","album_title":"Second"}}]}
        """
        let ratings = #"{"tracks":{"t":3,"s":2}}"#
        let api = try session(copies, ratings, copies, ratings,
                              #"{"kind":"track","item_id":"t","rating":4,"recording_copy_ids":["t","s"]}"#)
        let review = try await api.recordingCopies(song)
        try await api.rateCopies(XCTUnwrap(review), stars: 4)
        XCTAssertEqual(try body()["include_recording_copies"] as? Bool, true)
        XCTAssertEqual(calls.last?.httpMethod, "PUT")
    }

    func testLibraryEventsIgnoreJamAndPartialFrames() throws {
        var reader = JamEventReader()
        reader.library = true
        let bytes = "event: jam_changed\n\nevent: library_changed\ndata: {}\n\nevent: library_changed\n".utf8
        XCTAssertEqual(try bytes.filter { try reader.accept($0) }.count, 1)
    }
}
