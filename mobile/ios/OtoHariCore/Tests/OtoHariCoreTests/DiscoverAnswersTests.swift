import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

private let artist = "22222222-2222-4222-8222-222222222222"
private let group = "11111111-1111-4111-8111-111111111111"
private let picks = """
{"status":"ready","set":{"picks":[{"state":"open","album":{"title":"New","artist_name":"Band",
"artist_id":"\(artist)","musicbrainz_id":"\(group)","in_library":false,"requested":false}}]}}
"""
private let row = """
{"target":"artist","target_mbid":"\(artist)","kind":"not_artist","created_at":99,
"artist_name":"Band","release_name":"New","artist_mbid":"\(artist)","release_group_mbid":"\(group)"}
"""
private let history = #"{"items":[\#(row)]}"#

private let card = #"{"title":"New","artist_name":"Band","artist_id":"\#(artist)","musicbrainz_id":"\#(group)","in_library":false}"#
private let deck = #"{"queue_id":"session","items":[\#(card)]}"#
private let ignored = #"{"items":[{"release_group_mbid":"\#(group)","artist_mbid":"\#(artist)","artist_name":"Band","release_name":"New","ignored_at":99}]}"#
private let emptyLedger = #"{"items":[]}"#

private func top(_ album: String = card, key: String = "top_picks") throws -> ExploreItem {
    let raw = #"{"sections":[{"key":"\#(key)","content":{"shape":"picks","picks":{"items":[{"album":\#(album),"reasons":["From your jazz shelf"]}]}}}]}"#
    let document = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(raw.utf8)) as? Row)
    return try XCTUnwrap(discoverGuides(document).first?.items.first)
}

final class DiscoverAnswersClientTests: ClientFixture {
    func testCachedGuidesRespectWebFeedbackWithoutBlockingUnrelatedRows() async throws {
        let api = try fixture(providers, challenge, token, history, "missing", ignored, emptyLedger, "throttle")
        let session = try await api.link(name: "TV") { _ in }
        let ordinary = try top(key: "other")
        let guide = DiscoverGuide(title: "Mixed", items: [try top(), ordinary])
        let local = try await session.guidePage(DiscoverGuide(title: "Chart", items: [ordinary]))
        XCTAssertEqual(local.items.count, 1)
        XCTAssertEqual(calls.count, 3)
        for _ in 0..<2 {
            let filtered = try await session.guidePage(guide)
            XCTAssertEqual(filtered.items.count, 1)
            XCTAssertNil(filtered.items.first?.recommendation)
        }
        let restored = try await session.guidePage(guide)
        XCTAssertEqual(restored.items.count, 2)
        let partial = try await session.guidePage(guide)
        XCTAssertEqual(partial.items.count, 2)
        XCTAssertTrue(partial.notice.contains("previous answers"))
        XCTAssertEqual(calls.count, 8)
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testRecommendationEvidenceMustIdentifyThisAlbum() async throws {
        let evidence = #"{"release_group_mbid":"\#(group)","reason":{"line":"Because"},"seeds":[{"artist_mbid":"\#(artist)","name":"Seed"}]}"#
        let api = try fixture(providers, challenge, token, evidence, evidence.replacingOccurrences(of: group, with: artist))
        let session = try await api.link(name: "TV") { _ in }
        let pick = try XCTUnwrap(top().recommendation)
        let reason = try await session.pickReason(pick)
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/discover/picks/" + group + "/why")
        XCTAssertEqual(reason.seeds.first?.id, artist)
        XCTAssertTrue(reason.text.contains("Because"))
        do { _ = try await session.pickReason(pick); XCTFail() } catch DNError.invalidResponse {}
    }

    func testDeckRefreshJoinsWebBuildAndNeverReplacesANewerDeck() async throws {
        let newer = #"{"status":"ready","queue_id":"new"}"#
        let api = try fixture(providers, challenge, token, deck, #"{"status":"building"}"#, newer, newer)
        let session = try await api.link(name: "TV") { _ in }
        let page = try await session.boardGuides(["discover_queue_enabled": true], includeDeck: true)
        let guide = try XCTUnwrap(page.first)
        var polls = 0
        let joined = try await session.refreshDeck(guide) { polls += 1 }
        let changed = try await session.refreshDeck(guide) { polls += 1 }
        XCTAssertEqual(joined, .ready)
        XCTAssertEqual(changed, .ready)
        XCTAssertEqual(polls, 1)
        let current = try await session.boardGuides(["weekly_set_enabled": true], includeDeck: true)
        let modern = try XCTUnwrap(current.first)
        XCTAssertFalse(modern.canRefreshDeck)
        do { _ = try await session.refreshDeck(modern); XCTFail() } catch DNError.denied {}
        XCTAssertEqual(calls.count, 7)
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testDeckRefreshPostsOnceAndHasBoundedPolling() async throws {
        let same = #"{"status":"ready","queue_id":"session"}"#
        let active = #"{"status":"building"}"#
        let api = try fixture(providers, challenge, token, deck, same, #"{"action":"started","status":"building"}"#,
                              active, active, active, active, active, active, active, active, active, active, active, active,
                              same, #"{"action":"disabled","status":"idle"}"#)
        let session = try await api.link(name: "TV") { _ in }
        let page = try await session.boardGuides(["discover_queue_enabled": true], includeDeck: true)
        let guide = try XCTUnwrap(page.first)
        var polls = 0
        let building = try await session.refreshDeck(guide) { polls += 1 }
        XCTAssertEqual(building, .building)
        XCTAssertEqual(polls, 12)
        let posts = calls.dropFirst(3).filter { $0.httpMethod == "POST" }
        XCTAssertEqual(posts.count, 1)
        let post = try XCTUnwrap(posts.first)
        XCTAssertEqual(post.url?.path, "/dn/api/v3/discover/queue/generate")
        XCTAssertEqual(try JSONDecoder().decode([String: Bool].self, from: XCTUnwrap(post.httpBody)), ["force": true])
        XCTAssertTrue(calls.dropFirst(6).allSatisfy { $0.url?.path.hasSuffix("/queue/status") == true })
        let disabled = try await session.refreshDeck(guide) { polls += 1 }
        XCTAssertEqual(disabled, .disabled)
        XCTAssertEqual(polls, 12)
    }

    func testTopPicksUseAccountFeedbackAndRequireRealIdentities() async throws {
        let api = try fixture(providers, challenge, token, emptyLedger, emptyLedger, row)
        let session = try await api.link(name: "TV") { _ in }
        XCTAssertNil(try top(key: "other").recommendation)
        XCTAssertNil(try top(card.replacingOccurrences(of: group, with: "local")).recommendation)
        XCTAssertEqual(try top().note, "From your jazz shelf")
        let review = try await session.reviewRecommendation(XCTUnwrap(top().recommendation))
        XCTAssertEqual(review.actions, [.known, .notNow, .artist, .pass])
        let message = try await session.answerRecommendation(review, action: .artist)
        XCTAssertEqual(message, "Answer saved")
        let sent = try JSONDecoder().decode([String: String].self, from: XCTUnwrap(calls.last?.httpBody))
        XCTAssertEqual(sent["made_from"], "top_picks")
        XCTAssertEqual(sent["artist_mbid"], artist)
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/discover/feedback")
    }

    func testOldDeckOnlyOffersAlbumPassAndUndoChecksTheSavedVersion() async throws {
        let api = try fixture(providers, challenge, token, deck, "missing", emptyLedger, "missing", emptyLedger, "logout",
                              "missing", "missing", ignored, "missing",
                              "missing", ignored.replacingOccurrences(of: "99", with: "100"), "missing", ignored, "logout")
        let session = try await api.link(name: "TV") { _ in }
        let page = try await session.boardGuides(["discover_queue_enabled": true], includeDeck: true)
        let review = try await session.reviewRecommendation(XCTUnwrap(page.first?.items.first?.recommendation))
        XCTAssertEqual(review.actions, [.pass])
        do { _ = try await session.answerRecommendation(review, action: .artist); XCTFail() } catch DNError.denied {}
        let message = try await session.answerRecommendation(review, action: .pass)
        XCTAssertEqual(message, "Album hidden")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/discover/queue/ignore")
        let sent = try JSONDecoder().decode([String: String].self, from: XCTUnwrap(calls.last?.httpBody))
        XCTAssertEqual(Set(sent.keys), ["artist_name", "artist_mbid", "release_name", "release_group_mbid"])
        XCTAssertEqual(sent["release_group_mbid"], group)
        let choices = try await session.discoverChoices()
        let choice = try XCTUnwrap(choices.items.first)
        do { try await session.undoChoice(choice); XCTFail() } catch is AnswerChanged {}
        try await session.undoChoice(choice)
        XCTAssertEqual(calls.last?.httpMethod, "DELETE")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/discover/queue/ignored/" + group)
    }

    func testReviewRefusesChangedAnswersAndServerCapability() async throws {
        let api = try fixture(providers, challenge, token, emptyLedger, history, "missing", emptyLedger, emptyLedger, "missing", emptyLedger)
        let session = try await api.link(name: "TV") { _ in }
        let pick = try XCTUnwrap(top().recommendation)
        let review = try await session.reviewRecommendation(pick)
        do { _ = try await session.answerRecommendation(review, action: .pass); XCTFail() } catch is AnswerChanged {}
        let old = try await session.reviewRecommendation(pick)
        do { _ = try await session.answerRecommendation(old, action: .pass); XCTFail() } catch is AnswerChanged {}
        let anonymous = try XCTUnwrap(top(card.replacingOccurrences(of: artist, with: "unknown")).recommendation)
        let limited = try await session.reviewRecommendation(anonymous)
        XCTAssertTrue(limited.actions.isEmpty)
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testFailedWriteNeverFallsBackToLegacyIgnore() async throws {
        let api = try fixture(providers, challenge, token, emptyLedger, emptyLedger, "missing")
        let session = try await api.link(name: "TV") { _ in }
        let pick = try XCTUnwrap(top(card.replacingOccurrences(of: artist, with: "unknown")).recommendation)
        let review = try await session.reviewRecommendation(pick)
        XCTAssertFalse(review.actions.contains(.artist))
        do { _ = try await session.answerRecommendation(review, action: .pass); XCTFail() } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 6)
        XCTAssertEqual(calls.last?.httpMethod, "POST")
        let sent = try JSONDecoder().decode([String: String].self, from: XCTUnwrap(calls.last?.httpBody))
        XCTAssertNil(sent["artist_mbid"])
    }

    func testSendsArtistAnswerThenRechecksBeforeUndo() async throws {
        let api = try fixture(providers, challenge, token, picks, #"{"items":[]}"#, row, history, history, "logout")
        let session = try await api.link(name: "TV") { _ in }
        let week = try await session.weekly(.week)
        let receipt = try await session.decide(XCTUnwrap(week.albums.first), tab: .week, action: .artist)
        XCTAssertEqual(receipt, "Answer saved")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/discover/feedback")
        let data = try XCTUnwrap(calls.last?.httpBody)
        let sent = try JSONDecoder().decode([String: String].self, from: data)
        XCTAssertEqual(sent["kind"], "not_artist")
        XCTAssertEqual(sent["made_from"], "weekly_set")
        XCTAssertEqual(sent["artist_mbid"], artist)
        XCTAssertEqual(sent["release_group_mbid"], group)
        let answers = try await session.discoverAnswers()
        let answer = try XCTUnwrap(answers.first)
        XCTAssertEqual(answer.title, "Band")
        try await session.undoAnswer(answer)
        XCTAssertEqual(calls.dropFirst(3).compactMap(\.httpMethod), ["GET", "GET", "POST", "GET", "GET", "DELETE"])
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/discover/feedback/artist/" + artist)
    }

    func testBlocksStaleUndoUnknownAnswersAndUnavailableHistory() async throws {
        let api = try fixture(providers, challenge, token, picks, history,
            history.replacingOccurrences(of: "99", with: "100"),
            history.replacingOccurrences(of: "not_artist", with: "future"), #"{"error":"unavailable"}"#)
        let session = try await api.link(name: "TV") { _ in }
        let week = try await session.weekly(.week)
        let album = try XCTUnwrap(week.albums.first)
        let rows = try await session.discoverAnswers()
        let answer = try XCTUnwrap(rows.first)
        do { try await session.undoAnswer(answer); XCTFail("Removed a changed answer") } catch is AnswerChanged {}
        do {
            _ = try await session.decide(album, tab: .week, action: .artist)
            XCTFail("Overwrote an unknown answer")
        } catch is AnswerChanged {}
        do {
            _ = try await session.decide(album, tab: .week, action: .pass)
            XCTFail("Sent feedback without history")
        } catch {}
        XCTAssertEqual(calls.count, 8)
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testOnlyRequestsEligibleAlbumsAndKeepsApprovalState() async throws {
        let api = try fixture(providers, challenge, token, picks,
            #"{"success":true,"musicbrainz_id":"\#(group)","status":"awaiting_approval","message":"OK"}"#,
            picks.replacingOccurrences(of: #""requested":false"#, with: #""requested":true"#))
        let session = try await api.link(name: "TV") { _ in }
        let week = try await session.weekly(.week)
        let album = try XCTUnwrap(week.albums.first)
        XCTAssertTrue(album.actions(.past).isEmpty)
        let receipt = try await session.decide(album, tab: .week, action: .request)
        XCTAssertEqual(receipt, "Awaiting approval")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/requests/albums")
        XCTAssertEqual(calls.last?.httpMethod, "POST")
        let data = try XCTUnwrap(calls.last?.httpBody)
        let sent = try JSONDecoder().decode([String: String].self, from: data)
        XCTAssertEqual(sent, ["musicbrainz_id": group, "artist_mbid": artist, "album":"New", "artist":"Band", "made_from":"weekly_set"])
        let next = try await session.weekly(.week)
        let requested = try XCTUnwrap(next.albums.first)
        XCTAssertFalse(requested.actions(.week).contains(.request))
        do {
            _ = try await session.decide(requested, tab: .week, action: .request)
            XCTFail("Requested twice")
        } catch DNError.denied {}
        XCTAssertEqual(calls.count, 6)
    }
}

extension DiscoverAnswersClientTests {
    func testScopesActiveRequestsAndSeparatesReviewFromApproval() async throws {
        let api = try fixture(providers, challenge, token, "{}", """
        {"items":[
            {"request_kind":"track","track_title":"Track","album_title":"Record","artist_name":"Band",
             "status":"downloading","task_state":"downloading","progress":67.2},
            {"status":"pending","task_state":"awaiting_review"},
            {"status":"awaiting_approval","task_state":"downloading","progress":75},
            {"status":"pending","waiting_reason":"storage_full"},
            {"status":"downloading","progress":101}]}
        """)
        let session = try await api.link(name: "TV") { _ in }
        let page = try await session.requestActivity(.mine)
        XCTAssertEqual(calls.last?.url?.absoluteString, server + "/api/v3/requests/active?mine_only=true")
        guard page.items.count == 5 else { return XCTFail("Missing rows") }
        XCTAssertEqual(page.items.first?.title, "Track")
        XCTAssertEqual(page.items.first?.detail, "Band · Record")
        XCTAssertEqual(page.items.first?.progress, 67)
        XCTAssertEqual(page.items[1].status, "Waiting for release selection")
        XCTAssertEqual(page.items[2].status, "Awaiting approval")
        XCTAssertEqual(page.items[3].status, "Waiting for storage space")
        XCTAssertTrue(page.items.dropFirst().allSatisfy { $0.progress == nil })
    }

    func testHistoryFollowsServerPaginationAndRejectsMismatchedPages() async throws {
        let page = #"{"items":[{"status":"imported","album_title":"Record"}],"page":2,"total_pages":3}"#
        let api = try fixture(providers, challenge, token, "{}", page, "{}", page)
        let session = try await api.link(name: "TV") { _ in }
        let past = try await session.requestActivity(.history, page: 2)
        XCTAssertEqual(calls.last?.url?.absoluteString, server + "/api/v3/requests/history?page=2&page_size=30")
        XCTAssertEqual(past.pages, 3)
        XCTAssertEqual(past.items.first?.status, "Imported")
        do { _ = try await session.requestActivity(.history, page: 3); XCTFail() } catch DNError.invalidResponse {}
        do { _ = try await session.requestActivity(.mine, page: 2); XCTFail() } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 7)
    }
}

private let tuning = #"{"target":"\#(artist)","kind":"less_from_seed","name":"Band","created_at":9}"#
private let tuned = #"{"items":[\#(tuning)]}"#
private let seed = #"{"artist_mbid":"\#(artist)","name":"Band","plays":42,"imported_listens":4}"#
private let taste = #"{"updating":false,"groups":[{"anchor_name":"Band","share":0.6,"artists":[\#(seed),\#(seed)]}]}"#

extension DiscoverAnswersClientTests {
    func testRecommendationSourcesAndInfluence() async throws {
        let why = #"{"release_group_mbid":"\#(group)","seeds":[\#(seed),{"name":"No ID"},\#(seed)]}"#
        let api = try fixture(providers, challenge, token, picks, why, taste, #"{"items":[]}"#, tuned, tuned, tuned, "logout")
        let session = try await api.link(name: "TV") { _ in }
        let weekly = try await session.weekly(.week)
        let reason = try await session.pickReason(XCTUnwrap(weekly.albums.first))
        XCTAssertEqual(reason.seeds.map(\.id), [artist])
        let snapshot = try await session.discoverTaste()
        let cluster = try XCTUnwrap(snapshot.groups.first)
        XCTAssertEqual(cluster.share, 0.6)
        XCTAssertEqual(cluster.artists.count, 1)
        let band = try XCTUnwrap(cluster.artists.first)
        XCTAssertEqual(band.plays, 42)
        try await session.tune(band, influence: .less)
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/discover/tunings")
        let sent = try JSONDecoder().decode([String: String].self, from: XCTUnwrap(calls.last?.httpBody))
        XCTAssertEqual(sent, ["target": artist, "kind": "less_from_seed"])
        let rows = try await session.tunings()
        try await session.undoTuning(XCTUnwrap(rows.first))
        XCTAssertEqual(calls.last?.httpMethod, "DELETE")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/discover/tunings/less_from_seed/" + artist)
    }

    func testStaleIndividualGroupAndUnknownPreferencesArePreserved() async throws {
        let grouped = tuned.replacingOccurrences(of: #"{"target""#, with: #"{"group_label":"Band and more","target""#)
        let api = try fixture(providers, challenge, token, taste, tuned, tuned.replacingOccurrences(of: ":9", with: ":10"),
                              grouped, tuned.replacingOccurrences(of: "less_from_seed", with: "future"), tuned)
        let session = try await api.link(name: "TV") { _ in }
        let snapshot = try await session.discoverTaste()
        let band = try XCTUnwrap(snapshot.groups.first?.artists.first)
        let previous = try await session.tunings()
        do { try await session.undoTuning(XCTUnwrap(previous.first)); XCTFail() } catch is AnswerChanged {}
        for _ in 0..<2 {
            let rows = try await session.tunings()
            let row = try XCTUnwrap(rows.first)
            XCTAssertFalse(row.individual)
            do { try await session.undoTuning(row); XCTFail() } catch DNError.invalidResponse {}
        }
        do { try await session.tune(band, influence: .more); XCTFail() } catch is AnswerChanged {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }
}

private let prefs = #"{"set_day":"friday","depth":"next_door","app_playlists":true}"#

extension DiscoverAnswersClientTests {
    func testWeeklyPreferencesRoundTripOnlyKnownFields() async throws {
        let next = prefs.replacingOccurrences(of: "friday", with: "monday").replacingOccurrences(of: "next_door", with: "far_out")
        let session = try await fixture(providers, challenge, token, prefs, prefs, next).link(name: "TV") { _ in }
        let value = try await session.discoverPreferences()
        let original = try XCTUnwrap(value)
        try await session.saveDiscoverPreferences(original, draft: original)
        XCTAssertEqual(calls.count, 4)
        var draft = original
        draft.day = .monday
        draft.depth = .adventurous
        try await session.saveDiscoverPreferences(original, draft: draft)
        XCTAssertEqual(calls.last?.httpMethod, "PUT")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/discover/prefs")
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertEqual(body?.count, 3)
        XCTAssertEqual(body?["set_day"] as? String, "monday")
        XCTAssertEqual(body?["depth"] as? String, "far_out")
        XCTAssertEqual(body?["app_playlists"] as? Bool, true)
    }

    func testRefuseStaleOrUnsupportedWeeklyPreferences() async throws {
        let session = try await fixture(providers, challenge, token, prefs, prefs.replacingOccurrences(of: "friday", with: "tuesday"),
            String(prefs.dropLast()) + #","new":true}"#, prefs.replacingOccurrences(of: "next_door", with: "future"), "missing")
            .link(name: "TV") { _ in }
        let value = try await session.discoverPreferences()
        let original = try XCTUnwrap(value)
        var draft = original
        draft.playlists = false
        for _ in 0..<2 {
            do { try await session.saveDiscoverPreferences(original, draft: draft); XCTFail() } catch is AnswerChanged {}
        }
        for _ in 0..<2 {
            let result = try await session.discoverPreferences()
            XCTAssertNil(result)
        }
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }
}

private let fullTaste = #"{"updating":false,"groups":[{"group_no":0,"anchor_artist_mbid":"\#(artist)","anchor_name":"Band","share":0.6,"artists":[\#(seed),{"name":"Other","artist_mbid":"\#(group)"}]}]}"#
private let groupedRow = #"{"target":"\#(group)","name":"Other","kind":"less_from_seed","created_at":12,"group_anchor_mbid":"\#(artist)","group_label":"Band"}"#
private let groupedRows = #"{"items":[\#(groupedRow)]}"#

extension DiscoverAnswersClientTests {
    func testGroupUsesCurrentMembershipAndKeepsIndividualChoices() async throws {
        let api = try fixture(providers, challenge, token, fullTaste, tuned, fullTaste, tuned, groupedRows, groupedRows, groupedRows, "logout")
        let session = try await api.link(name: "TV") { _ in }
        let snapshot = try await session.discoverTaste()
        let cluster = try XCTUnwrap(snapshot.groups.first)
        let before = try await session.tunings()
        XCTAssertEqual(cluster.eligible(before), [group])
        try await session.tune(cluster, influence: .less, before: before)
        let sent = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertEqual(sent?["group_no"] as? Int, 0)
        XCTAssertNil(sent?["target"])
        let statements = try await session.tunings().statements()
        let statement = try XCTUnwrap(statements.first)
        XCTAssertTrue(try XCTUnwrap(statement.first).grouped)
        try await session.undoStatement(statement)
        XCTAssertEqual(calls.last?.httpMethod, "DELETE")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/discover/tunings/less_from_seed/" + group)
        XCTAssertEqual(calls.last?.url?.query, "group=true")
    }

    func testReorderedGroupAndStaleUndoAreReadOnly() async throws {
        let all = #"{"items":[\#(groupedRow),\#(groupedRow.replacingOccurrences(of: group, with: artist))]}"#
        let session = try await fixture(providers, challenge, token, fullTaste,
            fullTaste.replacingOccurrences(of: "group_no\":0", with: "group_no\":1"), all, groupedRows).link(name: "TV") { _ in }
        let snapshot = try await session.discoverTaste()
        let cluster = try XCTUnwrap(snapshot.groups.first)
        do { try await session.tune(cluster, influence: .more, before: []); XCTFail() } catch is AnswerChanged {}
        let statements = try await session.tunings().statements()
        XCTAssertEqual(statements.count, 1)
        let rows = try XCTUnwrap(statements.first)
        XCTAssertEqual(rows.count, 2)
        do { try await session.undoStatement(rows); XCTFail() } catch is AnswerChanged {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testDiscoverSourceDoesNotChangeScrobbling() async throws {
        let off = #"{"items":[{"target":"listenbrainz","name":"ListenBrainz","kind":"not_this_source","created_at":1}]}"#
        let session = try await fixture(providers, challenge, token, #"{"items":[]}"#, off, off, off, "logout").link(name: "TV") { _ in }
        try await session.excludeListenBrainz()
        let sent = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertEqual(sent?["target"] as? String, "listenbrainz")
        XCTAssertEqual(sent?["kind"] as? String, "not_this_source")
        let statements = try await session.tunings().statements()
        try await session.undoStatement(XCTUnwrap(statements.first))
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.url?.path.hasPrefix("/dn/api/v3/discover/tunings") == true })
        XCTAssertNil(calls.last?.url?.query)
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/discover/tunings/not_this_source/listenbrainz")
    }

    func testEditionSamplesMatchRecordingsBeforeTitlesAndRespectFlamePreferences() async throws {
        let edition = AlbumEdition(release: artist, description: "Deluxe", owned: false, pinned: false)
        let item = CatalogItem(kind: .album, title: "Record", artist: "First + Last", context: "", requested: false, group: group)
        let api = try fixture(providers, challenge, token, """
            {"tracks":[
            {"disc_number":1,"position":1,"title":"Renamed","recording_id":"\(group)"},
            {"disc_number":1,"position":2,"title":"A & B","recording_id":"\(artist)"},
            {"disc_number":1,"position":3,"title":" a & b ","recording_id":"bad"},
            {"disc_number":2,"position":1,"title":"Bonus","recording_id":"\(artist)"}]}
            """, #"{"track_popularity_flames":"off"}"#, #"{"track_popularity_flames":"standouts"}"#,
            #"{"recordings":{"\#(artist)":{"listens":400,"listeners":21}}}"#, "{}")
        let session = try await api.link(name: "TV") { _ in }
        let songs = try await session.editionSongs(item, edition: edition)
        let owned = Track(id: "1", title: "A & B", artistName: "", albumId: "", albumTitle: "",
                          seed: RadioSeed(["recording_mbid": group]))
        let samples = edition.songPreviews(songs, library: [owned], artist: item.artist, album: item.title)
        XCTAssertEqual(samples.keys.sorted(), [1, 3])
        XCTAssertNil(songs[2].recording)
        XCTAssertTrue(edition.songPreviews(songs, library: [], artist: " ", album: "Record").isEmpty)
        let local = AlbumEdition(release: artist, description: "Deluxe", owned: true, pinned: false)
        XCTAssertTrue(local.songPreviews(songs, library: [], artist: "Band", album: "Record").isEmpty)
        let initial = calls.count
        let sparse = try await session.editionFlames(Array(songs.dropFirst()))
        XCTAssertTrue(sparse.isEmpty)
        XCTAssertEqual(calls.count, initial)
        let disabled = try await session.editionFlames(songs)
        XCTAssertTrue(disabled.isEmpty)
        XCTAssertEqual(calls.count, initial + 1)
        let tiers = try await session.editionFlames(songs)
        XCTAssertEqual(tiers, [artist: .standout])
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertEqual(body?["recording_mbids"] as? [String], [group, artist])
        _ = try await session.previews(XCTUnwrap(samples[1]))
        let url = try XCTUnwrap(calls.last?.url)
        XCTAssertEqual(url.path, "/dn/api/v3/discover/track-preview")
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertEqual(query?.first { $0.name == "artist" }?.value, "First + Last")
        XCTAssertEqual(query?.first { $0.name == "track" }?.value, "A & B")
    }

    func testUpcomingReleasesSendExplicitDatesOnlyToSupportedServers() async throws {
        let modern = #"{"version":"3.6.0"}"#
        let older = #"{"version":"3.5.0"}"#
        let upcoming = """
        {"items":[{"title":"Album","artist_name":"Artist","release_group_mbid":"\(group)",
                    "first_release_date":"2098-04-06","in_library":false}]}
        """
        let scheduled = #"{"success":true,"musicbrainz_id":"\#(group)","status":"queued","scheduled_for":"2098-04-06"}"#
        let queued = #"{"success":true,"musicbrainz_id":"\#(group)","status":"queued"}"#
        let api = try await fixture(providers, challenge, token, modern, upcoming, modern, scheduled, older, queued, older)
            .link(name: "TV") { _ in }
        let feed = try await api.explore(.releases, upcoming: true)
        XCTAssertNil(feed.seenSection)
        XCTAssertTrue(calls.last?.url?.query?.contains("window=upcoming") == true)
        let release = try XCTUnwrap(feed.items.first?.album?.sample)
        let result = try await api.requestAlbum(release, edition: nil)
        XCTAssertEqual(result, "Scheduled for 2098-04-06")
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertEqual(body?.text("release_date"), "2098-04-06")
        let legacy = try await api.requestAlbum(release, edition: nil)
        XCTAssertEqual(legacy, "Requested")
        let original = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertNil(original?["release_date"])
        do { _ = try await api.explore(.releases, upcoming: true); XCTFail() } catch DNError.denied {}
        XCTAssertEqual(calls.last?.url?.lastPathComponent, "version")
    }

    func testValidateDatePrecisionBeforeScheduling() {
        for bad in ["2098", "2098-2", "2098-00", "2098-02-30", "2098-04-09Z", "2000-01-01"] {
            XCTAssertNil(releaseDate(bad, future: true))
        }
        XCTAssertEqual(releaseDate("2098-04", future: true), "2098-04")
        XCTAssertNil(releaseDate("2098-04"))
    }

    func testCatalogRequestRechecksEditionAndSendsExactlyTheConfirmedGroupAndRelease() async throws {
        let release = "33333333-3333-4333-8333-333333333333"
        let editions = #"{"items":[{"release_mbid":"\#(release)","title":"Deluxe","is_owned":false,"is_pinned":false}]}"#
        let api = try fixture(providers, challenge, token, """
            {"albums":[{"title":"Live","artist":"Band","kind":"album","in_library":false,
            "musicbrainz_id":"\(group)","requested":false}],"tracks":[]}
            """, editions,
            #"{"selected_release_mbid":"\#(release)","tracks":[{"title":"Song","disc_number":2,"position":1}]}"#,
            editions, #"{"success":true,"musicbrainz_id":"\#(group)","status":"awaiting_approval"}"#)
        let session = try await api.link(name: "TV") { _ in }
        let hits = try await session.catalogSearch("Live")
        let item = try XCTUnwrap(hits.items.first)
        let choices = try await session.albumEditions(item)
        let choice = try XCTUnwrap(choices.first)
        let songs = try await session.editionSongs(item, edition: choice)
        XCTAssertEqual(songs.first?.number, "2.1")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/albums/\(group)/editions/\(release)/tracks")
        let receipt = try await session.requestAlbum(item, edition: choice)
        XCTAssertEqual(receipt, "Awaiting approval")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/requests/albums")
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertEqual(body?.text("release_mbid"), release)
        XCTAssertEqual(body?.text("musicbrainz_id"), group)
        XCTAssertNil(body?["monitor_artist"])
    }

    func testRejectsStaleOrOwnedEditionsAndWrongReceipts() async throws {
        let api = try fixture(providers, challenge, token, #"{"items":[]}"#,
            #"{"items":[{"release_mbid":"\#(artist)","is_owned":true}]}"#,
            #"{"success":true,"musicbrainz_id":"\#(artist)","status":"queued"}"#)
        let session = try await api.link(name: "TV") { _ in }
        let choice = AlbumEdition(release: artist, description: "CD", owned: false, pinned: false)
        let item = CatalogItem(kind: .album, title: "Album", artist: "Band", context: "", requested: false, group: group, requestable: true)
        for _ in 0..<2 {
            do { _ = try await session.requestAlbum(item, edition: choice); XCTFail("Stale or owned") } catch DNError.denied {}
        }
        let song = CatalogItem(kind: .track, title: "Song", artist: "Band", context: "", requested: false)
        do { _ = try await session.requestAlbum(song, edition: nil); XCTFail("Track") } catch DNError.denied {}
        XCTAssertEqual(calls.dropFirst(3).map(\.httpMethod), ["GET", "GET"])
        do { _ = try await session.requestAlbum(item, edition: nil); XCTFail("Wrong album") } catch DNError.invalidResponse {}
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertNil(body?["release_mbid"])
        XCTAssertEqual(calls.count, 6)
    }
}

private let listening = """
{"now_playing_visibility":"track_hidden","scrobble_to_lastfm":false,
"scrobble_to_listenbrainz":true,"auto_request_personal_mix":false,"auto_request_state":"none",
"year_review_include_listens":true,"navidrome_handles_external_scrobbles":1,"future":"secret"}
"""

extension DiscoverAnswersClientTests {
    func testDiscoverySourceDoesNotChangeScrobblingOrUnknownFields() async throws {
        let first = listening.replacingOccurrences(of: "{", with: #"{"primary_music_source":"listenbrainz","#)
        let next = first.replacingOccurrences(of: #""listenbrainz""#, with: #""lastfm""#)
        let api = try await fixture(providers, challenge, token, first, first, next, next, listening).link(name: "TV") { _ in }
        let loaded = try await api.listeningPreferences()
        let original = try XCTUnwrap(loaded)
        XCTAssertEqual(original.source, .listenBrainz)
        var draft = original
        draft.source = .lastFM
        try await api.saveListeningPreferences(original, draft: draft)
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? [String: String]
        XCTAssertEqual(body, ["primary_music_source": "lastfm"])
        do { try await api.saveListeningPreferences(original, draft: draft); XCTFail() } catch is AnswerChanged {}
        let older = try await api.listeningPreferences()
        let legacy = try XCTUnwrap(older)
        XCTAssertNil(legacy.source)
        do { try await api.saveListeningPreferences(legacy, draft: draft); XCTFail() } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.filter { $0.httpMethod == "PUT" }.count, 1)
    }

    func testAlbumFlamesPreserveAppearanceAndDetectWebEdits() async throws {
        let old = #"{"track_popularity_flames":"all","theme":"paper"}"#
        let next = old.replacingOccurrences(of: "all", with: "standouts")
        let api = try await fixture(providers, challenge, token, "missing", old.replacingOccurrences(of: "all", with: "future"),
                                    old, old, next, next, old, old).link(name: "TV") { _ in }
        for _ in 0..<2 {
            let unsupported = try await api.albumFlameSetting()
            XCTAssertNil(unsupported)
        }
        let loaded = try await api.albumFlameSetting()
        let original = try XCTUnwrap(loaded)
        try await api.saveAlbumFlameSetting(original, next: original)
        try await api.saveAlbumFlameSetting(original, next: .standouts)
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/me/appearance")
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? [String: String]
        XCTAssertEqual(body, ["track_popularity_flames": "standouts"])
        do { try await api.saveAlbumFlameSetting(original, next: .off); XCTFail() } catch is AnswerChanged {}
        XCTAssertEqual(calls.filter { $0.httpMethod == "PUT" }.count, 1)
        do { try await api.saveAlbumFlameSetting(original, next: .off); XCTFail() } catch DNError.invalidResponse {}
    }

    func testRefreshIsIndependentAndOnlyAcknowledgesKnownResponses() async throws {
        let api = try await fixture(providers, challenge, token, #"{"status":"started"}"#, #"{"status":"already_running"}"#,
                                    #"{"error":"unlinked"}"#, "missing", #"{"status":"unknown"}"#).link(name: "TV") { _ in }
        for status in [PersonalMixRefresh.started, .running, .unlinked, .unsupported] {
            let result = try await api.refreshPersonalMix()
            XCTAssertEqual(result, status)
        }
        do { _ = try await api.refreshPersonalMix(); XCTFail() } catch DNError.invalidResponse {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "POST" && $0.url?.path == "/dn/api/v3/requests/personal-mix/refresh" })
    }

    func testAccountSaveOnlyWritesExplicitChanges() async throws {
        let next = listening.replacingOccurrences(of: "track_hidden", with: "offline")
            .replacingOccurrences(of: "mix\":false", with: "mix\":true")
            .replacingOccurrences(of: "none", with: "pending")
        let active = listening.replacingOccurrences(of: "{", with: #"{"scrobble_to_servers":true,"#)
        let session = try await fixture(providers, challenge, token, active, listening, next).link(name: "TV") { _ in }
        let value = try await session.listeningPreferences()
        let old = try XCTUnwrap(value)
        XCTAssertEqual(old.customScrobbling, true)
        XCTAssertEqual(old.visibility, .hidden)
        XCTAssertEqual(old.flags[.lastFM], false)
        XCTAssertEqual(old.flags[.year], true)
        XCTAssertNil(old.flags[.navidrome])
        try await session.saveListeningPreferences(old, draft: old)
        XCTAssertEqual(calls.count, 4)
        var draft = old
        draft.visibility = .offline
        draft.flags[.mix] = true
        try await session.saveListeningPreferences(old, draft: draft)
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/me/scrobble-preferences")
        XCTAssertEqual(calls.last?.httpMethod, "PUT")
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row
        XCTAssertEqual(body?.count, 2)
        XCTAssertEqual(body?["now_playing_visibility"] as? String, "offline")
        XCTAssertEqual(body?["auto_request_personal_mix"] as? Bool, true)
    }

    func testAccountSaveRejectsStaleOrUnavailableFieldsAndUnconfirmedReplies() async throws {
        let session = try await fixture(providers, challenge, token, "missing",
            #"{"now_playing_visibility":"unknown","scrobble_to_lastfm":"false"}"#, listening,
            listening.replacingOccurrences(of: "track_hidden", with: "full"), listening, listening)
            .link(name: "TV") { _ in }
        for _ in 0..<2 {
            let unsupported = try await session.listeningPreferences()
            XCTAssertNil(unsupported)
        }
        let value = try await session.listeningPreferences()
        let old = try XCTUnwrap(value)
        var draft = old
        draft.flags[.navidrome] = true
        do { try await session.saveListeningPreferences(old, draft: draft); XCTFail() } catch DNError.invalidResponse {}
        draft = old
        draft.visibility = .offline
        do { try await session.saveListeningPreferences(old, draft: draft); XCTFail() } catch is AnswerChanged {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
        do { try await session.saveListeningPreferences(old, draft: draft); XCTFail() } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.last?.httpMethod, "PUT")
    }
}

private let loved = #"{"artist_mbid":"\#(artist)","artist_name":"Band","stated_at":1797000000000}"#
private let saved = #"{"items":[\#(loved)],"limit":1}"#

extension DiscoverAnswersClientTests {
    func testArtistShortcutReadsOnlyTheCurrentListenersList() async throws {
        let api = try fixture(providers, challenge, token, saved)
        let session = try await api.link(name: "TV") { _ in }
        let before = calls.count
        let page = try await session.discoverChoices(artistsOnly: true)
        XCTAssertEqual(page.loved?.full, true)
        XCTAssertEqual(calls.count, before + 1)
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/discover/stated-artists")
        XCTAssertEqual(calls.last?.httpMethod, "GET")
    }

    func testLoveAndRemoveAreScopedToStatedArtists() async throws {
        let api = try fixture(providers, challenge, token, #"{"items":[],"limit":1}"#, loved, saved, history, tuned, saved, "logout")
        let session = try await api.link(name: "TV") { _ in }
        try await session.loveArtist(XCTUnwrap(CatalogArtist(id: artist, name: "Band", detail: "", local: nil)))
        XCTAssertEqual(calls.last?.httpMethod, "PUT")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/discover/stated-artists/" + artist)
        let put = try XCTUnwrap(calls.last)
        XCTAssertEqual(try JSONDecoder().decode([String: String].self, from: XCTUnwrap(put.httpBody)), ["artist_name": "Band"])
        let page = try await session.discoverChoices()
        XCTAssertEqual(page.loved?.full, true)
        XCTAssertEqual(page.items.map(\.key), ["love:" + artist, "answer:artist:" + artist, "tune:" + artist])
        XCTAssertEqual(page.ordered(first: "tune:" + artist).first?.section, "Your tuning")
        try await session.undoChoice(XCTUnwrap(page.items.first))
        XCTAssertEqual(calls.last?.httpMethod, "DELETE")
        XCTAssertEqual(calls.last?.url, put.url)
    }

    func testGuardFullAndChangedListsAndSpecialPurposeArtists() async throws {
        let api = try fixture(providers, challenge, token, saved, saved,
                              saved.replacingOccurrences(of: "1797000000000", with: "1797000000001"))
        let session = try await api.link(name: "TV") { _ in }
        let start = calls.count
        let special = try XCTUnwrap(CatalogArtist(id: "89ad4ac3-39f7-470e-963a-56509c546377", name: "Various Artists", detail: "", local: nil))
        XCTAssertFalse(special.canLove)
        do { try await session.loveArtist(special); XCTFail() } catch DNError.invalidResponse {}
        let other = try XCTUnwrap(CatalogArtist(id: group, name: "Other", detail: "", local: nil))
        do { try await session.loveArtist(other); XCTFail() } catch is AnswerChanged {}
        let list = try await session.lovedArtists()
        do { try await session.removeLovedArtist(XCTUnwrap(list.items.first)); XCTFail() } catch is AnswerChanged {}
        XCTAssertEqual(calls.dropFirst(start).map(\.httpMethod), ["GET", "GET", "GET"])
    }

    func testChoicePreviewsRespectHeadingsAndPartialServers() async throws {
        let api = try fixture(providers, challenge, token, "missing", history, groupedRows, fullTaste)
        let session = try await api.link(name: "TV") { _ in }
        let start = calls.count
        let shelves: [HomeShelf] = [.told, .groups]
        let headings = try await session.homePicks(shelves, headings: Set(shelves))
        XCTAssertEqual(Set(headings.previews.keys), Set(shelves))
        XCTAssertTrue(headings.previews.values.allSatisfy { $0.cards.isEmpty })
        XCTAssertEqual(calls.count, start)
        let result = try await session.homePicks(shelves)
        let preview = try XCTUnwrap(result.previews[.told])
        XCTAssertTrue(preview.note.contains("Artists you love"))
        XCTAssertEqual(preview.cards.compactMap(\.preference), ["answer:artist:" + artist, "tune:" + artist])
        XCTAssertEqual(result.previews[.groups]?.cards.first?.preference, artist)
    }

    func testUnsupportedPreferencesRemainReadOnlyAndInvalidArtistListsStayUnavailable() async throws {
        let api = try fixture(providers, challenge, token, #"{"items":[\#(loved),\#(loved)],"limit":10}"#,
                              history.replacingOccurrences(of: "not_artist", with: "future"), "missing")
        let session = try await api.link(name: "TV") { _ in }
        let start = calls.count
        let page = try await session.discoverChoices()
        XCTAssertNil(page.loved)
        let item = try XCTUnwrap(page.items.first)
        XCTAssertFalse(item.editable)
        do { try await session.undoChoice(item); XCTFail() } catch {}
        XCTAssertEqual(calls.count - start, 3)
    }
}

extension DiscoverAnswersClientTests {
    func testSuggestOnlyEligibleArtistsAndOpenSelectedGroupFirst() async throws {
        let candidate = #"{"kind":"artist","title":"Band","disambiguation":"UK","musicbrainz_id":"\#(artist)"}"#
        let api = try fixture(providers, challenge, token, """
            {"status":"partial","results":[\(candidate),\(candidate),
             {"kind":"album","title":"Album","musicbrainz_id":"\(group)"},
             {"kind":"artist","title":"Local only"},
             {"kind":"artist","title":"Various","musicbrainz_id":"89ad4ac3-39f7-470e-963a-56509c546377"}]}
            """, """
            {"updating":false,"groups":[{"anchor_name":"Local","share":0.6,"artists":[\(seed)]},
                {"anchor_name":"Other","share":0.4,"anchor_artist_mbid":"\(group)","artists":[]}]}
            """)
        let session = try await api.link(name: "TV") { _ in }
        let start = calls.count
        let empty = try await session.suggestLovedArtists(" x ")
        XCTAssertTrue(empty.artists.isEmpty)
        let result = try await session.suggestLovedArtists(" Band & Co ")
        XCTAssertEqual(result.artists.map(\.detail), ["UK"])
        XCTAssertTrue(result.incomplete)
        XCTAssertEqual(calls.count, start + 1)
        let url = try XCTUnwrap(calls.last?.url)
        XCTAssertEqual(url.path, "/dn/api/v3/search/suggest")
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertEqual(query?.first(where: { $0.name == "q" })?.value, "Band & Co")
        XCTAssertEqual(query?.first(where: { $0.name == "limit" })?.value, "10")
        let groups = try await session.discoverTaste()
        XCTAssertEqual(groups.ordered(first: group).first?.name, "Other")
        XCTAssertEqual(groups.ordered(first: "missing").first?.name, "Local")
    }
}
