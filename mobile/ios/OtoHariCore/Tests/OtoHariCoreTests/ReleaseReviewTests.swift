import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

private let me = #"{"id":"listener","role":"user"}"#
private let admin = #"{"id":"admin","role":"admin"}"#
private let releaseGroupID = "11111111-1111-4111-8111-111111111111"
private let recording = "22222222-2222-4222-8222-222222222222"
private let active = """
{"items":[{"user_id":"listener","request_kind":"track","track_title":"Track","requested_at":13,
"musicbrainz_id":"\(recording)","track_release_group_mbid":"\(releaseGroupID)","status":"queued","task_state":"awaiting_review","task_id":"t"}]}
"""
private let tasks = """
{"items":[{"id":"t","release_group_mbid":"\(releaseGroupID)","user_id":"listener","status":"queued",
"held_for_review":false,"search_job_id":"j","candidate_index":null}],"page_size":1}
"""
private let job = """
{"job_id":"j","release_group_mbid":"\(releaseGroupID)","status":"completed","candidates":[
{"candidate_index":9,"title":"Record","tier":"refused","source":"plugin:Source","format":"FLAC","size_bytes":1234,
"note":{"text":"Large"},"refusal":["over_size_cap"],"files":[{"filename":"private/Track.flac","size":1234}]}]}
"""

final class ReleaseReviewClientTests: ClientFixture {
    private func firstRequest(_ api: DroppedNeedle.LibrarySession, _ lane: RequestLane = .mine) async throws -> RequestHandle {
        let page = try await api.requestActivity(lane)
        return try XCTUnwrap(page.items.first?.request)
    }

    func testAddingSongsRequiresFreshApprovalWhenCountChanges() async throws {
        let cards = """
        {"cards":[],"library_adds":[{"id":"adds:b","user_id":"b","created_at":"now","requester_name":"B","waiting":2,
            "items":[{"album_id":"one","title":"First","artist_name":"A","songs":1,"asked_at":"now"},
                     {"album_id":"two","title":"Second","artist_name":"A","songs":null,"asked_at":"later"}]}]}
        """
        let api = try await fixture(providers, challenge, token, admin, "{}", cards, admin, "{}",
                                    cards.replacingOccurrences(of: #""songs":1"#, with: #""songs":2"#)).link(name: "TV") { _ in }
        let batches = try await api.playlistApprovals()
        let card = try XCTUnwrap(batches.first)
        XCTAssertEqual(card.items.first?.partialAdd, true)
        XCTAssertEqual(card.items.first?.songs, 1)
        XCTAssertEqual(card.items.last?.partialAdd, false)
        do { try await api.decidePlaylist(card, approved: ["one"]); XCTFail() } catch is RequestChanged {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    private let scheduled = """
        {"items":[{"user_id":"listener","request_kind":"album","album_title":"Album","requested_at":13,
        "musicbrainz_id":"\(releaseGroupID)","status":"queued","scheduled_for":"2098-04-06","waiting_reason":"scheduled_for_release"}]}
        """
    private let modern = #"{"version":"3.6.0"}"#

    func testScheduledRequestsRevalidateBeforeEarlyDispatch() async throws {
        let api = try await fixture(providers, challenge, token, me, scheduled, modern, me, scheduled, #"{"success":true}"#,
                                    modern, me, scheduled.replacingOccurrences(of: "2098-04-06", with: "2098-04-08"),
                                    #"{"version":"3.5.0"}"#).link(name: "TV") { _ in }
        let page = try await api.requestActivity(.mine)
        let entry = try XCTUnwrap(page.items.first)
        XCTAssertEqual(entry.status, "Scheduled")
        XCTAssertTrue(entry.detail.contains("2098-04-06"))
        let request = try XCTUnwrap(entry.request)
        XCTAssertEqual(request.actions, [.searchNow, .cancel])
        try await api.changeRequest(request, action: .searchNow)
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/requests/active/\(releaseGroupID)/dispatch-now")
        XCTAssertNil(calls.last?.url?.query)
        for _ in 0..<2 {
            do { try await api.changeRequest(request, action: .searchNow); XCTFail() }
            catch is RequestChanged {}
        }
        XCTAssertEqual(calls.dropFirst(3).filter { $0.httpMethod == "POST" }.count, 1)
    }

    func testEarlyDispatchRestrictedToOwnerOrAdminAndUnstartedAlbums() async throws {
        let shared = scheduled.replacingOccurrences(of: "listener", with: "other")
        let api = try await fixture(providers, challenge, token, me, shared, admin, modern, shared,
                                    me, scheduled.replacingOccurrences(of: "queued", with: "awaiting_approval"),
                                    me, scheduled.replacingOccurrences(of: "scheduled_for_release", with: "settings_unreadable"),
                                    me, scheduled.replacingOccurrences(of: "2098-04-06", with: "2098-02-31")).link(name: "TV") { _ in }
        let listener = try await firstRequest(api)
        XCTAssertEqual(listener.actions, [.withdraw])
        let manager = try await firstRequest(api, .all)
        XCTAssertTrue(manager.actions.contains(.searchNow))
        for status in ["Awaiting approval", "Waiting for server settings", "Scheduled"] {
            let page = try await api.requestActivity(.mine)
            let row = try XCTUnwrap(page.items.first)
            XCTAssertEqual(row.status, status)
            XCTAssertFalse(try XCTUnwrap(row.request).actions.contains(.searchNow))
        }
    }

    func testServerOutagesRespectViewerAndOlderServers() async throws {
        let paused = """
        {"items":[],"page_size":30,"sources_paused":true,"client_issues":[
            {"client":"deemix","kind":"not_signed_in"},{"client":"private","kind":"not_set_up"}]}
        """
        let api = try fixture(providers, challenge, token, me, paused, admin, "{}", paused, admin, "{}", #"{"items":[],"page_size":30}"#)
        let session = try await api.link(name: "TV") { _ in }
        let listener = try await session.serverDownloads()
        let manager = try await session.serverDownloads()
        let legacy = try await session.serverDownloads()
        XCTAssertEqual(listener.sourceNotice, "DN downloads are paused until a source is available.")
        XCTAssertEqual(manager.sourceNotice, "DN downloads are paused until a source is available.\ndeemix needs sign-in.")
        XCTAssertNil(legacy.sourceNotice)
        XCTAssertNil(session.downloadSourcesPage(listener))
        XCTAssertNil(session.downloadSourcesPage(legacy))
        XCTAssertEqual(session.downloadSourcesPage(manager)?.path, "/dn/settings")
        XCTAssertEqual(session.downloadSourcesPage(manager)?.query, "tab=sources")
        XCTAssertEqual(session.scrobbleServersPage?.fragment, "my-scrobble-servers")
    }

    func testFilteredHistoryRetryRechecksPageAndSortAndUsesTrackReleaseCover() async throws {
        let items = """
        {"page":2,"total":40,"total_pages":2,"items":[{"user_id":"listener","request_kind":"track",
        "artist_name":"Band","track_title":"Track","requested_at":13,"completed_at":16,"musicbrainz_id":"\(recording)",
        "track_release_group_mbid":"\(releaseGroupID)","status":"failed"}]}
        """
        let api = try fixture(providers, challenge, token, me, items, me, items, #"{"success":true}"#)
        let session = try await api.link(name: "Phone") { _ in }
        var filter = RequestHistoryFilter()
        filter.status = .failed
        filter.order = .oldest
        let page = try await session.requestActivity(.history, page: 2, filter: filter)
        XCTAssertEqual(page.total, 40)
        let row = try XCTUnwrap(page.items.first)
        XCTAssertEqual(row.artworkGroup, releaseGroupID)
        XCTAssertEqual(row.date?.timeIntervalSince1970, 16)
        XCTAssertEqual(row.sample?.kind, .track)
        try await session.changeRequest(XCTUnwrap(row.request), action: .retry)
        XCTAssertEqual(calls[4].url?.query, "page=2&page_size=30&status=failed&sort=oldest")
        XCTAssertEqual(calls[4].url, calls[6].url)
        XCTAssertEqual(calls.last?.httpMethod, "POST")
    }

    func testTrackMatchUsesContainingGroupAndOriginalIndexWithExplicitOverride() async throws {
        let api = try fixture(providers, challenge, token, me, active, #"{"items":[{"id":"other"}],"page_size":1}"#, tasks, job,
                              me, active, tasks, job, #"{"task_id":"started"}"#)
        let session = try await api.link(name: "TV") { _ in }
        let review = try await session.releaseReview(firstRequest(session))
        XCTAssertTrue(calls[5].url?.query?.contains("release_group_mbid=" + releaseGroupID) == true)
        XCTAssertTrue(calls[6].url?.query?.contains("page=2") == true)
        let match = try XCTUnwrap(review.matches.first)
        XCTAssertEqual(match.files, ["Track.flac"])
        XCTAssertEqual(match.warnings, ["Exceeds your size limit"])
        do { try await session.selectRelease(review, match: match, overrideSettings: false); XCTFail() } catch DNError.denied {}
        XCTAssertEqual(calls.count, 8)
        try await session.selectRelease(review, match: match, overrideSettings: true)
        XCTAssertEqual(calls.dropFirst(3).filter { $0.httpMethod != "GET" }.count, 1)
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/downloads/search/j/pick")
        let data = try XCTUnwrap(calls.last?.httpBody)
        let sent = try JSONSerialization.jsonObject(with: data) as? [String: Any]
        XCTAssertEqual(sent?["candidate_index"] as? Int, 9)
        XCTAssertEqual(sent?["confirm_policy_break"] as? Bool, true)
    }

    func testRejectsChangedCandidateOrTaskBeforeSubmitting() async throws {
        let api = try fixture(providers, challenge, token, me, active, tasks, job, me, active, tasks,
                              job.replacingOccurrences(of: "private/", with: "changed/"),
                              me, active.replacingOccurrences(of: "awaiting_review", with: "importing"))
        let session = try await api.link(name: "TV") { _ in }
        let review = try await session.releaseReview(firstRequest(session))
        let match = try XCTUnwrap(review.matches.first)
        do { try await session.selectRelease(review, match: match, overrideSettings: true); XCTFail() } catch is RequestChanged {}
        do { try await session.endSearch(review, choice: .stop); XCTFail() } catch is RequestChanged {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testSkipsHeldTasksUnknownPolicyAndRepeatedTaskPages() async throws {
        let duplicate = #"{"items":[{"id":"other"}],"page_size":1}"#
        let api = try fixture(providers, challenge, token, me, active, tasks.replacingOccurrences(of: "false", with: "true"),
                              duplicate, duplicate, tasks, job.replacingOccurrences(of: "over_size_cap", with: "future"))
        let session = try await api.link(name: "TV") { _ in }
        let handle = try await firstRequest(session)
        for _ in 0..<2 {
            do { _ = try await session.releaseReview(handle); XCTFail() } catch is RequestChanged {}
        }
        let review = try await session.releaseReview(handle)
        XCTAssertFalse(try XCTUnwrap(review.matches.first).canPick)
        XCTAssertEqual(calls.count, 10)
    }

    func testOnlyStableNewAdminReviewsOtherAccountsAndMineFiltersOlderServers() async throws {
        let api = try fixture(providers, challenge, token, admin, "{}", active, admin, #"{"version":"3.4.0-rc1"}"#, active,
                              admin, #"{"version":"v3.4.0+dist"}"#, active, me)
        let session = try await api.link(name: "TV") { _ in }
        let mine = try await session.requestActivity(.mine)
        XCTAssertTrue(mine.items.isEmpty)
        let older = try await firstRequest(session, .all)
        XCTAssertFalse(older.canReview)
        let newer = try await firstRequest(session, .all)
        XCTAssertTrue(newer.canReview)
        do { _ = try await session.requestActivity(.approvals); XCTFail() } catch DNError.denied {}
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/me")
    }

    func testWithdrawalUsesRecordingIDAndKindAndRechecksBeforeCancellation() async throws {
        let shared = active.replacingOccurrences(of: "listener", with: "other")
        let api = try fixture(providers, challenge, token, me, shared, me, shared, #"{"success":true}"#,
                              me, active, me, active.replacingOccurrences(of: "13", with: "14"))
        let session = try await api.link(name: "TV") { _ in }
        let handle = try await firstRequest(session)
        XCTAssertFalse(handle.canReview)
        XCTAssertEqual(handle.actions, [.withdraw])
        try await session.changeRequest(handle, action: .withdraw)
        XCTAssertEqual(calls.last?.httpMethod, "DELETE")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/requests/active/" + recording)
        XCTAssertEqual(calls.last?.url?.query, "kind=track")
        let own = try await firstRequest(session)
        do { try await session.changeRequest(own, action: .cancel); XCTFail() } catch is RequestChanged {}
        XCTAssertEqual(calls.dropFirst(3).filter { $0.httpMethod != "GET" }.count, 1)
    }

    private var approvalCards: String { #"{"cards":[{"id":"33333333-3333-4333-8333-333333333333","name":"Weekend","requester_name":"Listener","created_at":"2026-10-11T11:11:11Z","source":"playlist","waiting":2,"items":[{"musicbrainz_id":"11111111-1111-4111-8111-111111111111","title":"Album 1","artist_name":"Artist","song_count":2},{"musicbrainz_id":"22222222-2222-4222-8222-222222222222","title":"Album 2","artist_name":"Artist"}]}]}"# }

    func testPlaylistDecisionsSendOnlyApprovedGroups() async throws {
        let session = try await fixture(providers, challenge, token, admin, "{}", approvalCards, admin, "{}", approvalCards,
                                        #"{"approved":1,"rejected":1,"skipped":0}"#).link(name: "TV") { _ in }
        let list = try await session.playlistApprovals()
        let card = try XCTUnwrap(list.first)
        XCTAssertEqual(card.items.first?.songs, 2)
        try await session.decidePlaylist(card, approved: [releaseGroupID])
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/requests/approvals/batches/" + card.id + "/decide")
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertEqual(body?["approve"] as? [String], [releaseGroupID])
    }

    func testSongApprovalsUseRecordingIDsAndRefuseChangedAlbumsOrUnknownKinds() async throws {
        let songs = #"""
        {"cards":[{"id":"33333333-3333-4333-8333-333333333333","name":"Weekend","requester_name":"Listener",
        "created_at":"2026-10-11T11:11:11Z","source":"import","request_kind":"track","waiting":1,
        "items":[{"musicbrainz_id":"\#(recording)","release_group_mbid":"\#(releaseGroupID)","title":"Song","artist_name":"Artist","album_title":"Record"}]}]}
        """#
        let changed = songs.replacingOccurrences(of: releaseGroupID, with: "44444444-4444-4444-8444-444444444444")
        let session = try await fixture(providers, challenge, token, admin, "{}", songs, admin, "{}", songs,
                                        #"{"approved":1,"rejected":0,"skipped":0}"#, admin, "{}", changed, admin, "{}",
                                        songs.replacingOccurrences(of: "track", with: "future")).link(name: "TV") { _ in }
        let list = try await session.playlistApprovals()
        let card = try XCTUnwrap(list.first)
        XCTAssertTrue(card.tracks)
        XCTAssertEqual(card.items.first?.albumTitle, "Record")
        try await session.decidePlaylist(card, approved: [recording])
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertEqual(body?["approve"] as? [String], [recording])
        do { try await session.decidePlaylist(card, approved: [recording]); XCTFail() } catch is RequestChanged {}
        do { _ = try await session.playlistApprovals(); XCTFail() } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.dropFirst(3).filter { $0.httpMethod == "POST" }.count, 1)
    }

    func testChangedPlaylistCannotSilentlyDeclineNewOrReplacedAlbums() async throws {
        let changed = approvalCards.replacingOccurrences(of: recording, with: "33333333-3333-4333-8333-333333333333")
        let session = try await fixture(providers, challenge, token, admin, "{}", approvalCards, admin, "{}", changed)
            .link(name: "TV") { _ in }
        let list = try await session.playlistApprovals()
        do { try await session.decidePlaylist(list[0], approved: [releaseGroupID]); XCTFail() } catch is RequestChanged {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testPlaylistDecisionsRequireAdminAndCompleteUniqueEntries() async throws {
        let duplicate = approvalCards.replacingOccurrences(of: recording, with: releaseGroupID)
        let session = try await fixture(providers, challenge, token, me, admin, "{}", duplicate).link(name: "TV") { _ in }
        do { _ = try await session.playlistApprovals(); XCTFail() } catch DNError.denied {}
        XCTAssertEqual(calls.count, 4)
        do { _ = try await session.playlistApprovals(); XCTFail() } catch DNError.invalidResponse {}
    }

    func testApprovalsAndRetriesRespectRequestStatus() async throws {
        let approvals = active.replacingOccurrences(of: "queued", with: "awaiting_approval")
        let past = active.replacingOccurrences(of: "queued", with: "failed")
            .replacingOccurrences(of: #""items""#, with: #""page":1,"total_pages":1,"items""#)
        let api = try fixture(providers, challenge, token, admin, "{}", approvals, admin, "{}", approvals, #"{"success":true}"#,
                              me, past, me, past, #"{"success":false}"#)
        let session = try await api.link(name: "TV") { _ in }
        let row = try await firstRequest(session, .approvals)
        XCTAssertEqual(row.actions, [.approve, .reject])
        try await session.changeRequest(row, action: .approve)
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/requests/approvals/\(recording)/approve")
        let retry = try await firstRequest(session, .history)
        do { try await session.changeRequest(retry, action: .retry); XCTFail() } catch is RequestChanged {}
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/requests/retry/" + recording)
    }
}

extension ReleaseReviewClientTests {
    func testOrdinaryAlbumPickUsesNoOverrideAndKeepWatchingTargetsSearch() async throws {
        let album = active.replacingOccurrences(of: #""track""#, with: #""album""#)
            .replacingOccurrences(of: recording, with: releaseGroupID)
        let normal = job.replacingOccurrences(of: "refused", with: "recommended")
            .replacingOccurrences(of: #"["over_size_cap"]"#, with: "[]")
            .replacingOccurrences(of: #""candidate_index":9"#, with: #""candidate_index":0"#)
        let api = try fixture(providers, challenge, token, me, album, tasks, normal,
            me, album, tasks, normal, #"{"task_id":"started"}"#,
            me, album, tasks, normal, #"{"success":true,"state":"watching"}"#)
        let session = try await api.link(name: "TV") { _ in }
        let review = try await session.releaseReview(firstRequest(session))
        let match = try XCTUnwrap(review.matches.first)
        do { try await session.selectRelease(review, match: match, overrideSettings: true); XCTFail() } catch DNError.denied {}
        try await session.selectRelease(review, match: match, overrideSettings: false)
        let data = try XCTUnwrap(calls.last?.httpBody)
        let sent = try JSONSerialization.jsonObject(with: data) as? [String: Any]
        XCTAssertEqual(sent?["confirm_policy_break"] as? Bool, false)
        XCTAssertEqual(sent?["candidate_index"] as? Int, 0)
        XCTAssertTrue(review.choices.contains(.watch))
        try await session.endSearch(review, choice: .watch)
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/downloads/search/j/dismiss")
    }
}

private func transferPage(_ tasks: String..., size: Int = 30) -> String {
    #"{"page":1,"page_size":\#(size),"items":[\#(tasks.joined(separator: ","))]}"#
}

private func transfer(_ id: String, _ status: String, _ extra: String = "", held: Bool = false) -> String {
    """
    {"id":"\(id)","status":"\(status)","user_id":"listener","download_type":"album","artist_name":"Artist",
    "album_title":"Title","release_group_mbid":"\(releaseGroupID)","source":"soulseek","attempt_number":1,"retry_count":0,
    "held_for_review":\(held),"created_at":123.1,"files_completed":0,"files_total":4\(extra)}
    """
}

private let queuedTransfer = transfer("remote", "downloading",
    #","candidate_index":4,"remote_queued":true,"has_next_source":true,"downloaded_bytes":0,"progress_percent":0"#)
private let partialTransfer = transfer("old", "partial",
    #","year":2021,"retry_max":2,"next_retry_at":200,"reason":{"text":"Missing files"},"search_job_id":"prev","candidate_index":4,"source_username":"peer""#)

extension ReleaseReviewClientTests {
    private func album(_ origin: String, pinned: Bool = true, id: String = "old") -> String {
        transfer(id, "partial", #","origin":"\#(origin)","edition_pinned":\#(pinned),"release_mbid":"\#(recording)""#)
    }

    func testEditionIsDroppedOnlyByExplicitChoiceOnAnEligibleAlbum() async throws {
        let page = transferPage(album("user"))
        let success = #"{"success":true,"task_id":"new"}"#
        let session = try await fixture(providers, challenge, token, me, page, me, page, success, me, page, success,
            me, page, #"{"success":true}"#, me, transferPage(album("approval")),
            me, transferPage(album("user", pinned: false))).link(name: "TV") { _ in }
        let rows = try await session.serverDownloads().items
        let row = try XCTUnwrap(rows.first)
        XCTAssertTrue(row.detail.contains("Pinned edition"))
        XCTAssertEqual(row.actions, [.retryPinned, .retryAny, .search, .searchAny])
        _ = try await session.changeTransfer(row, action: .retryPinned)
        XCTAssertNil(calls.last?.url?.query)
        _ = try await session.changeTransfer(row, action: .retryAny)
        XCTAssertEqual(calls.last?.httpMethod, "POST")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/downloads/tasks/old/retry")
        XCTAssertEqual(calls.last?.url?.query, "drop_edition_pin=true")
        for _ in 0..<3 {
            do { _ = try await session.changeTransfer(row, action: .retryAny); XCTFail() } catch is RequestChanged {}
        }
        XCTAssertEqual(calls.dropFirst(3).filter { $0.httpMethod == "POST" }.count, 3)
    }

    func testTrackUpgradeMissingFilesAndUnknownOriginsNeverBroaden() async throws {
        let page = transferPage(album("upgrade"), album("edition", id: "two"), album("future", id: "three"),
            album("user", id: "four").replacingOccurrences(of: #""album""#, with: #""track""#),
            transfer("missing", "failed", #","edition_pinned":true,"origin":"user""#))
        let session = try await fixture(providers, challenge, token, me, page).link(name: "TV") { _ in }
        let rows = try await session.serverDownloads().items
        XCTAssertEqual(rows.count, 5)
        XCTAssertTrue(rows.allSatisfy { !$0.actions.contains(.retryAny) && !$0.actions.contains(.searchAny) })
        XCTAssertTrue(rows.last?.actions.isEmpty == true)
    }

    func testManualSearchDistinguishesReferenceFromPinAndRejectsReusedJob() async throws {
        let pinned = transferPage(album("user"))
        let any = transferPage(album("user", pinned: false))
        let start = #"{"status":"searching","job_id":"j"}"#
        let reference = #"{"edition_pinned":false,"release_mbid":"\#(recording)","# + job.dropFirst()
        let session = try await fixture(providers, challenge, token, me, pinned, me, pinned, start, me, pinned, reference,
            me, pinned, start, me, pinned, reference, me, any, me, any, start).link(name: "TV") { _ in }
        func payload() throws -> [String: Any] {
            try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? [String: Any])
        }
        let rows = try await session.serverDownloads().items
        let row = try XCTUnwrap(rows.first)
        let result = try await session.changeTransfer(row, action: .search)
        XCTAssertEqual(try payload()["release_mbid"] as? String, recording)
        do { _ = try await session.releaseReview(XCTUnwrap(result.review)); XCTFail() } catch is RequestChanged {}
        let next = try await session.changeTransfer(row, action: .searchAny)
        XCTAssertNil(try payload()["release_mbid"])
        let review = try await session.releaseReview(XCTUnwrap(next.review))
        XCTAssertEqual(review.matches.count, 1)
        let newer = try await session.serverDownloads().items
        let unpinned = try XCTUnwrap(newer.first)
        XCTAssertEqual(unpinned.actions, [.retry, .search])
        _ = try await session.changeTransfer(unpinned, action: .search)
        XCTAssertNil(try payload()["release_mbid"])
    }

    func testAlbumDoesNotFallBackToGlobalClearOrExposeAnotherGroup() async throws {
        let schema = """
        {"paths":{"/api/v3/downloads/clear":{"post":{"parameters":[
            {"in":"query","name":"release_group_mbid","schema":{"type":"string"}}]}}}}
        """
        let page = transferPage(transfer("a", "failed"))
        let session = try await fixture(providers, challenge, token, me, page, "{}",
            schema.replacingOccurrences(of: "query", with: "header"), schema, me, transferPage(transfer("a", "completed")),
            me, page.replacingOccurrences(of: releaseGroupID, with: recording), schema, me, page, #"{"cleared":1}"#).link(name: "TV") { _ in }
        let view = try await session.serverDownloads(group: releaseGroupID)
        XCTAssertEqual(view.historyAction, "Dismiss album notices")
        XCTAssertTrue(view.historyPrompt.contains("this album only"))
        for _ in 0..<2 {
            do { _ = try await session.hideDownloadHistory(view); XCTFail() } catch is AlbumDismissalUnavailable {}
        }
        do { _ = try await session.hideDownloadHistory(view); XCTFail() } catch is RequestChanged {}
        do { _ = try await session.serverDownloads(group: releaseGroupID); XCTFail() } catch is RequestChanged {}
        do { _ = try await session.serverDownloads(group: ""); XCTFail() } catch is RequestChanged {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
        let count = try await session.hideDownloadHistory(view)
        XCTAssertEqual(count, 1)
        let probes = calls.filter { $0.url?.path == "/dn/openapi.json" }
        XCTAssertEqual(probes.count, 4)
        XCTAssertTrue(probes.allSatisfy {
            $0.value(forHTTPHeaderField: "Authorization") == nil && $0.value(forHTTPHeaderField: "Cache-Control") == "no-cache"
        })
        XCTAssertTrue(calls.filter { $0.url?.path.hasSuffix("/tasks") == true }.allSatisfy {
            $0.url?.query?.contains("release_group_mbid=" + releaseGroupID) == true
        })
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/downloads/clear")
        XCTAssertEqual(calls.last?.url?.query, "release_group_mbid=" + releaseGroupID)
    }

    func testCompletedScheduledAndHeldTransfersDoNotOfferDismissal() async throws {
        let page = transferPage(transfer("a", "completed"), partialTransfer, transfer("h", "failed", held: true))
        let session = try await fixture(providers, challenge, token, me, page).link(name: "TV") { _ in }
        let view = try await session.serverDownloads(group: releaseGroupID)
        XCTAssertFalse(view.canHideHistory)
        do { _ = try await session.hideDownloadHistory(view); XCTFail() } catch is RequestChanged {}
        XCTAssertEqual(calls.count, 5)
    }

    func testHideHistoryChecksScopeAndUsesTheServerTotal() async throws {
        let api = try await fixture(providers, challenge, token, me, transferPage(transfer("t", "completed")), me,
                                    #"{"cleared":39}"#).link(name: "TV") { _ in }
        let page = try await api.serverDownloads()
        XCTAssertTrue(page.historyPrompt.contains("for your account across all pages"))
        let count = try await api.hideDownloadHistory(page)
        XCTAssertEqual(count, 39)
        XCTAssertEqual(calls.last?.httpMethod, "POST")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/downloads/clear")
    }

    func testHideHistoryRequiresKnownHistoryAndUnchangedRole() async throws {
        let api = try await fixture(providers, challenge, token, me,
            transferPage(queuedTransfer, partialTransfer, transfer("h", "failed", held: true)),
            admin, #"{"version":"3.4.0"}"#, transferPage(transfer("t", "completed")), me).link(name: "TV") { _ in }
        let activePage = try await api.serverDownloads()
        XCTAssertFalse(activePage.canHideHistory)
        let page = try await api.serverDownloads()
        XCTAssertTrue(page.historyPrompt.contains("everyone on this server"))
        do { _ = try await api.hideDownloadHistory(page); XCTFail() } catch is RequestChanged {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testExactLastDownloadPageDoesNotRequestExtraLanes() async throws {
        let last = #"{"has_more":false,"# + transferPage(queuedTransfer, size: 1).dropFirst()
        let api = try await fixture(providers, challenge, token, me, String(last)).link(name: "TV") { _ in }
        let page = try await api.serverDownloads()
        XCTAssertFalse(page.hasMore)
        XCTAssertEqual(calls.count, 5)
    }

    func testDownloadsIncludeActiveLanesOnceAndRespectOwnershipAndHolds() async throws {
        let held = transfer("h", "failed", held: true)
        let other = transfer("foreign", "queued").replacingOccurrences(of: "listener", with: "other")
        let session = try await fixture(providers, challenge, token, me, transferPage(held, partialTransfer, queuedTransfer, other, size: 4),
            transferPage(queuedTransfer), transferPage(transfer("import", "processing")),
            transferPage(transfer("choose", "queued", #","search_job_id":"j""#), queuedTransfer)).link(name: "TV") { _ in }
        let page = try await session.serverDownloads()
        XCTAssertTrue(page.hasMore)
        XCTAssertEqual(page.items.map(\.id), ["h", "choose", "import", "remote", "old"])
        XCTAssertTrue(calls.last?.url?.query?.contains("status=queued") == true)
        XCTAssertTrue(try XCTUnwrap(page.items.first).actions.isEmpty)
        XCTAssertNotNil(page.items.first { $0.id == "choose" }?.review)
        XCTAssertEqual(page.items.first { $0.id == "remote" }?.stage, .queued)
        let last = try XCTUnwrap(page.items.last)
        XCTAssertEqual(last.stage, .retries)
        XCTAssertEqual(last.reason, "Missing files")
        XCTAssertEqual(last.actions, [.retry, .search, .stop])
    }

    func testSwitchingSourceRechecksBytesAndCandidate() async throws {
        let page = transferPage(queuedTransfer)
        let session = try await fixture(providers, challenge, token, me, page, me,
            page.replacingOccurrences(of: "index\":4", with: "index\":6"), me,
            page.replacingOccurrences(of: "bytes\":0", with: "bytes\":3"), me, page,
            #"{"success":true,"candidate_index":5}"#).link(name: "TV") { _ in }
        let tasks = try await session.serverDownloads()
        let task = try XCTUnwrap(tasks.items.first)
        for _ in 0..<2 {
            do { _ = try await session.changeTransfer(task, action: .next); XCTFail() } catch is RequestChanged {}
        }
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
        _ = try await session.changeTransfer(task, action: .next)
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/downloads/tasks/remote/next-source") == true)
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertEqual(body?["expected_candidate_index"] as? Int, 4)
    }

    func testManualSearchReusesReviewAndRechecksBeforePicking() async throws {
        let page = transferPage(partialTransfer)
        let session = try await fixture(providers, challenge, token, me, page, me, page, #"{"status":"searching","job_id":"j"}"#,
            me, page, job, me, page, job, #"{"task_id":"new"}"#).link(name: "TV") { _ in }
        let tasks = try await session.serverDownloads()
        let task = try XCTUnwrap(tasks.items.first)
        let result = try await session.changeTransfer(task, action: .search)
        let search = try XCTUnwrap(result.review)
        XCTAssertTrue(search.belongs(to: task))
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/downloads/search/album") == true)
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertEqual(body?["release_group_mbid"] as? String, releaseGroupID)
        XCTAssertEqual(body?["year"] as? Int, 2021)
        let review = try await session.releaseReview(search)
        try await session.selectRelease(review, match: XCTUnwrap(review.matches.first), overrideSettings: true)
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/downloads/search/j/pick") == true)
    }

    func testReimportRequiresAdminAndRetryChecksSuccess() async throws {
        let page = transferPage(partialTransfer)
        let version = #"{"version":"3.4.0"}"#
        let session = try await fixture(providers, challenge, token, admin, version, page, me,
            admin, version, page, #"{"success":false}"#, admin, version, page, #"{"success":true,"task_id":"new"}"#)
            .link(name: "TV") { _ in }
        let tasks = try await session.serverDownloads()
        let task = try XCTUnwrap(tasks.items.first)
        XCTAssertTrue(task.actions.contains(.reimport))
        do { _ = try await session.changeTransfer(task, action: .reimport); XCTFail() } catch is RequestChanged {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
        do { _ = try await session.changeTransfer(task, action: .stop); XCTFail() } catch is RequestChanged {}
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/old/cancel") == true)
        _ = try await session.changeTransfer(task, action: .retry)
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/old/retry") == true)
    }
}

extension ReleaseReviewClientTests {
    func testPendingTaskCannotBePickedAfterTheWebClientSelectsAnotherSource() async throws {
        let page = transferPage(transfer("choose", "queued", #","search_job_id":"j""#),
                                transfer("malformed", "queued", #","search_job_id":"../j""#))
        let changed = transferPage(transfer("choose", "queued", #","search_job_id":"j","candidate_index":9"#))
        let session = try await fixture(providers, challenge, token, me, page, me, page, job, me, changed)
            .link(name: "TV") { _ in }
        let tasks = try await session.serverDownloads()
        XCTAssertNil(tasks.items.last?.review)
        XCTAssertTrue(tasks.items.allSatisfy { $0.actions.isEmpty })
        let review = try await session.releaseReview(XCTUnwrap(tasks.items.first?.review))
        do {
            try await session.selectRelease(review, match: XCTUnwrap(review.matches.first), overrideSettings: true)
            XCTFail()
        } catch is RequestChanged {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }
}
