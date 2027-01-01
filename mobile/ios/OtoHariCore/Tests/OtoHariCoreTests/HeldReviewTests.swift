import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

private let listener = #"{"id":"u","role":"user"}"#
private let adminUser = #"{"id":"a","role":"admin"}"#
private let recordingID = "12121212-1212-4121-8121-121212121212"
private let heldPage = """
{"entries":[{"id":8,"state":"held","origin":"import_folder","album_title":"Album","created_at":42,
 "artist_name":"Artist","recording_mbid":"\(recordingID)","files":[
 {"id":4,"original_name":"two.wav","track_number":2,"source_task_id":"mine","created_at":10,"actions":["use_this_version","get_from_album"]},
 {"id":3,"original_name":"one.wav","track_number":1,"source_task_id":"mine","created_at":11,"actions":["recheck","retry","future"]},
 {"id":5,"original_name":"other.wav","track_number":3,"source_task_id":"theirs","created_at":13,"actions":["import"]}]}]}
"""
private let heldReceipt = #"{"imported":1,"already_owned":0,"discarded":0,"still_held":1,"message":"Done."}"#

private let needsEdition = heldPage.replacingOccurrences(of: "\"album_title\"", with: "\"check_album_id\":\"local\",\"album_title\"")
    .replacingOccurrences(of: "\"original_name\":\"one.wav\"", with: "\"reason\":\"album_needs_check\",\"original_name\":\"one.wav\"")
private let editionStatus = """
{"album_id":"local","identity_revision":7,"state":"unidentified","files_by_itself":true,
 "candidates":[{"album_title":"Album","matched_files":0,"release_mbid":"\(recordingID)"}]}
"""
private let editionPlan = """
{"album_id":"local","identity_revision":7,"release_mbid":"\(recordingID)","title":"Album",
 "artist_name":"Artist","is_current":false,"kept_count":0,"extra_count":1,"missing_count":1,"duplicate_count":0,
 "other_version_count":0,"files":[{"local_track_id":"t1","title":"Other","fate":"extra"}],"tracks":[{"disc_number":1,"position":1,"title":"Song"}]}
"""

final class HeldReviewClientTests: ClientFixture {
    private let head = """
        {"items":[{"id":9,"created_at":90,"state":"held","origin":"download","files":[
        {"id":11,"original_name":"x.flac","source_task_id":"mine","created_at":1,"actions":[]}]}],
        "next_cursor":"after_9","total":2}
        """
    private let tail = heldPage.replacingOccurrences(of: #""entries""#, with: #""next_cursor":null,"items""#)
        .replacingOccurrences(of: #""original_name":"two.wav""#, with: #""original_name":"upload/two.wav","display_name":"two.wav""#)

    func testReviewFollowsScopedCursorAndRechecksSecondPage() async throws {
        let api = try await fixture(providers, challenge, token, adminUser, head, adminUser, tail,
                                    adminUser, head, tail, heldReceipt).link(name: "TV") { _ in }
        let first = try await api.heldReview(task: "mine")
        XCTAssertTrue(first.hasMore)
        XCTAssertEqual(first.total, 2)
        let all = try await api.moreHeld(first)
        XCTAssertFalse(all.hasMore)
        XCTAssertEqual(all.entries.map(\.id), [9, 8])
        let entry = try XCTUnwrap(all.entries.last)
        XCTAssertEqual(entry.files.last?.name, "two.wav")
        _ = try await api.applyHeld(all, entry: entry, ids: [4], action: .version)
        for index in [6, 9] {
            let query = try XCTUnwrap(calls[index].url?.query)
            XCTAssertTrue(query.contains("task_id=mine"))
            XCTAssertTrue(query.contains("all=true"))
            XCTAssertTrue(query.contains("cursor=after_9"))
        }
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/held/8/import") == true)
    }

    func testPaginationRejectsLoopsAndAccountChanges() async throws {
        let api = try await fixture(providers, challenge, token, adminUser, head, adminUser, head, listener)
            .link(name: "TV") { _ in }
        let first = try await api.heldReview(task: "mine")
        for _ in 0..<2 {
            do { _ = try await api.moreHeld(first); XCTFail() } catch is RequestChanged {}
        }
        XCTAssertEqual(calls.count, 8)
    }

    func testChangedOriginalBehindSameDisplayNameBlocksImport() async throws {
        let api = try await fixture(providers, challenge, token, adminUser, head, adminUser, tail, adminUser, head,
                                    tail.replacingOccurrences(of: "upload/", with: "new/")).link(name: "TV") { _ in }
        let first = try await api.heldReview(task: "mine")
        let all = try await api.moreHeld(first)
        let entry = try XCTUnwrap(all.entries.last)
        do { _ = try await api.applyHeld(all, entry: entry, ids: [4], action: .version); XCTFail() }
        catch is RequestChanged {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testOptionalAudioAndAdminOwnership() async throws {
        let wire = heldPage.replacingOccurrences(of: #""id":8"#, with: #""id":8,"user_id":"u","user_name":"River""#)
            .replacingOccurrences(of: #""id":4"#, with: #""id":4,"sample_rate":44100,"bit_depth":16,"bit_rate":910"#)
        let api = try await fixture(providers, challenge, token, adminUser, wire, listener, wire, adminUser, heldPage)
            .link(name: "TV") { _ in }
        let admin = try await api.heldReview()
        XCTAssertEqual(admin.entries.first?.ownerName, "River")
        XCTAssertEqual(admin.entries.first?.files.first { $0.id == 4 }?.detail, "16-bit · 44100 Hz · 910 kbps")
        let mine = try await api.heldReview()
        let legacy = try await api.heldReview()
        XCTAssertEqual(mine.entries.first?.ownerName, "")
        XCTAssertEqual(legacy.entries.first?.ownerName, "")
    }

    func testHeldEditionRequiresExplicitOverrideAndOnlyRetriesEligibleFiles() async throws {
        let saved = #"{"status":{"album_id":"local","release_mbid":"\#(recordingID)","state":"chosen"}}"#
        let api = try await fixture(providers, challenge, token, adminUser, needsEdition, editionStatus, editionPlan,
            adminUser, needsEdition, editionStatus, editionPlan, saved, heldReceipt).link(name: "TV") { _ in }
        let review = try await api.heldReview()
        let options = try await api.heldEditions(XCTUnwrap(review.entries.first))
        let match = try await api.heldPlan(options, release: XCTUnwrap(options.choices.first))
        XCTAssertTrue(match.automatic && match.overrideNeeded)
        XCTAssertEqual(match.tracks, ["1.1  Song · Missing", "Library · Other · extra"])
        do { _ = try await api.applyHeldPlan(review, plan: match, ids: [3], useAnyway: false); XCTFail() } catch is RequestChanged {}
        do { _ = try await api.applyHeldPlan(review, plan: match, ids: [3,4], useAnyway: true); XCTFail() } catch is RequestChanged {}
        XCTAssertEqual(calls.count, 7)
        _ = try await api.applyHeldPlan(review, plan: match, ids: [3], useAnyway: true)
        let put = calls[calls.count - 2]
        XCTAssertEqual(put.httpMethod, "PUT")
        XCTAssertTrue(put.url!.path.hasSuffix("/library/albums/local/edition"))
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(put.httpBody)) as? Row)
        XCTAssertEqual(body["expected_identity_revision"] as? Int, 7)
        XCTAssertEqual(body["release_mbid"] as? String, recordingID)
        XCTAssertEqual(body["use_anyway"] as? Bool, true)
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/held/8/import") == true)
        XCTAssertEqual(try heldBody()["file_ids"] as? [Int], [3])
    }

    func testHeldEditionSwappedFilesWithUnchangedTotals() async throws {
        let swapped = editionPlan.replacingOccurrences(of: "t1", with: "t2")
        let api = try await fixture(providers, challenge, token, adminUser, needsEdition, editionStatus, editionPlan,
                                    adminUser, needsEdition, editionStatus, swapped).link(name: "TV") { _ in }
        let review = try await api.heldReview()
        let options = try await api.heldEditions(XCTUnwrap(review.entries.first))
        let match = try await api.heldPlan(options, release: XCTUnwrap(options.choices.first))
        do { _ = try await api.applyHeldPlan(review, plan: match, ids: [3], useAnyway: true); XCTFail() } catch is RequestChanged {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testHeldEditionChangedOnWebDoesNotWrite() async throws {
        let stale = editionPlan.replacingOccurrences(of: ":7,", with: ":8,")
        let api = try await fixture(providers, challenge, token, adminUser, needsEdition, editionStatus, editionPlan,
                                    adminUser, needsEdition, editionStatus, stale).link(name: "TV") { _ in }
        let review = try await api.heldReview()
        let options = try await api.heldEditions(XCTUnwrap(review.entries.first))
        let match = try await api.heldPlan(options, release: XCTUnwrap(options.choices.first))
        do { _ = try await api.applyHeldPlan(review, plan: match, ids: [3], useAnyway: true); XCTFail() } catch is RequestChanged {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testHeldCurrentEditionPartialOutcomeWithoutRetry() async throws {
        let current = editionStatus.replacingOccurrences(of: "\"unidentified\"", with: "\"unconfirmed\",\"release_mbid\":\"\(recordingID)\"")
        let same = editionPlan.replacingOccurrences(of: "false", with: "true")
        let confirmed = #"{"album_id":"local","release_mbid":"\#(recordingID)","state":"confirmed"}"#
        let api = try await fixture(providers, challenge, token, adminUser, needsEdition, current, same,
            adminUser, needsEdition, current, same, confirmed, "{}").link(name: "TV") { _ in }
        let review = try await api.heldReview()
        let options = try await api.heldEditions(XCTUnwrap(review.entries.first))
        let match = try await api.heldPlan(options, release: XCTUnwrap(options.choices.first))
        XCTAssertFalse(match.overrideNeeded)
        let outcome = try await api.applyHeldPlan(review, plan: match, ids: [3], useAnyway: false)
        XCTAssertTrue(outcome.hasPrefix("Edition saved."))
        XCTAssertEqual(calls.count, 13)
        XCTAssertTrue(calls[11].url!.path.hasSuffix("/edition/confirm"))
        XCTAssertEqual(calls[11].httpMethod, "POST")
    }

    private func heldBody() throws -> Row {
        try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row)
    }

    func testHeldScopeAndEligibleIDs() async throws {
        let api = try await fixture(providers, challenge, token, listener, heldPage, listener, heldPage, heldReceipt)
            .link(name: "TV") { _ in }
        let page = try await api.heldReview(task: "mine")
        let entry = try XCTUnwrap(page.entries.first)
        XCTAssertEqual(entry.files.map(\.id), [3, 4])
        XCTAssertTrue(page.rechecks.isEmpty)
        XCTAssertEqual(calls.last?.url?.query, "task_id=mine")
        XCTAssertTrue(entry.effect(.discard).contains("Permanently"))
        XCTAssertTrue(entry.eligible([3, 4], .match).isEmpty)
        for ids: Set<Int> in [[3, 4], []] {
            do {
                _ = try await api.applyHeld(page, entry: entry, ids: ids, action: .version)
                XCTFail("Invalid subset sent")
            } catch is RequestChanged {}
        }
        XCTAssertEqual(calls.count, 5)
        let message = try await api.applyHeld(page, entry: entry, ids: [4], action: .version)
        XCTAssertEqual(message, "1 imported, 1 still held. Done.")
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/held/8/import") == true)
        XCTAssertEqual(try heldBody()["file_ids"] as? [Int], [4])
    }

    func testHeldCuratorChoiceAndGroup() async throws {
        let results = #"{"results":[{"title":"Same","musicbrainz_id":"\#(recordingID)"},{"title":"Repeat","musicbrainz_id":"\#(recordingID)"},{"title":"Invalid"}]}"#
        let api = try await fixture(providers, challenge, token, adminUser, heldPage, results, adminUser, heldPage, heldReceipt)
            .link(name: "TV") { _ in }
        let page = try await api.heldReview()
        XCTAssertEqual(calls.last?.url?.query, "all=true")
        let albums = try await api.heldAlbums(query: "A+B")
        XCTAssertEqual(albums.count, 1)
        XCTAssertTrue(calls.last?.url?.query?.contains("A%2BB") == true)
        let entry = try XCTUnwrap(page.entries.first)
        _ = try await api.applyHeld(page, entry: entry, ids: [3, 4], action: .match, album: albums.first)
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/held/8/match") == true)
        XCTAssertEqual(try heldBody()["release_group_mbid"] as? String, recordingID)
        XCTAssertEqual(try heldBody()["file_ids"] as? [Int], [3, 4])
    }

    func testHeldReviewRejectsChangedFilesAndRolesAndMissingEndpoint() async throws {
        let changed = heldPage.replacingOccurrences(of: "two.wav", with: "new.wav")
        let api = try await fixture(providers, challenge, token, adminUser, heldPage, listener, heldPage,
                                    adminUser, changed, adminUser, "missing").link(name: "TV") { _ in }
        let page = try await api.heldReview()
        let entry = try XCTUnwrap(page.entries.first)
        for _ in 0..<2 {
            do {
                _ = try await api.applyHeld(page, entry: entry, ids: [4], action: .discard)
                XCTFail("Stale review")
            } catch is RequestChanged {}
        }
        do { _ = try await api.heldReview(); XCTFail("Old server") } catch DNError.invalidResponse {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testHeldPreviewStaysOnServerWithBoundedRange() async throws {
        var time = 0.0
        let input = [providers, challenge, token, listener, heldPage]
        let api = try await DroppedNeedle(address: server, clientID: "otohari-tv", fetch: { request, limit in
            let index = self.calls.count
            self.calls.append(request)
            if index < input.count { return Reply(status: 200, data: Data(input[index].utf8)) }
            XCTAssertEqual(limit, 2_097_152)
            XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer test")
            XCTAssertEqual(request.value(forHTTPHeaderField: "Range"), "bytes=0-2097151")
            XCTAssertTrue(request.url?.path.hasSuffix("/held/files/3/audio") == true)
            return Reply(status: index == 7 ? 200 : 206, data: Data([1, 2]), type: index == 6 ? "text/html" : "audio/flac")
        }, now: { time }, wait: { time += Double($0) }).link(name: "TV") { _ in }
        let page = try await api.heldReview()
        let file = try XCTUnwrap(page.entries.first?.files.first)
        let clips = try await api.previews(file.sample(artist: "Artist"))
        let clip = try XCTUnwrap(clips.first)
        let sample = try await api.previewBytes(clip)
        XCTAssertEqual(sample, Data([1, 2]))
        for _ in 0..<2 {
            do { _ = try await api.previewBytes(clip); XCTFail("Bad audio response") } catch DNError.invalidResponse {}
        }
    }

    func testRecheckRejectsDuplicateOrUnrelatedReceipts() async throws {
        let item = #"{"entry_id":8,"file_id":3,"status":"imported"}"#
        let api = try await fixture(providers, challenge, token, listener, heldPage, listener, heldPage,
            #"{"results":[\#(item),\#(item)]}"#, listener, heldPage,
            #"{"results":[{"entry_id":8,"file_id":4,"status":"imported"}]}"#).link(name: "TV") { _ in }
        let review = try await api.heldReview()
        for _ in 0..<2 {
            do { _ = try await api.recheckHeld(review); XCTFail() } catch is RequestChanged {}
        }
    }

    func testHeldEntryAndRecordingIDs() async throws {
        let check = #"{"results":[{"entry_id":8,"file_id":3,"status":"imported"}]}"#
        let api = try await fixture(providers, challenge, token, listener, heldPage, listener, heldPage, check,
                                    listener, heldPage, #"{"success":true}"#).link(name: "TV") { _ in }
        let page = try await api.heldReview()
        let result = try await api.recheckHeld(page)
        XCTAssertEqual(result, "1 imported · 0 still held · 0 failed")
        XCTAssertEqual(try heldBody()["entry_ids"] as? [Int], [8])
        let entry = try XCTUnwrap(page.entries.first)
        _ = try await api.applyHeld(page, entry: entry, ids: [4], action: .album)
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/requests/tracks/\(recordingID)/from-album") == true)
    }
}
