import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class OfflineModeClientTests: ClientFixture {
    func testPhoneOfflinePolicyFollowsSessionCopiesAndAllowsLogout() async throws {
        let phone = try await fixture(providers, challenge, token, #"{"conversion":"original"}"#, "logout")
            .link(name: "Phone") { _ in }
        let copy = phone
        let song = Track(id: "a", title: "Song", artistName: "Artist", albumId: "same", albumTitle: "Album")
        phone.policy.offlineOnly = true
        let key = "pins.v1." + String(repeating: "a", count: 64)
        let profile = try await resolveProfile(fetch: { try await copy.conversionState() }, cached: { key })
        XCTAssertEqual(profile.key, key)
        XCTAssertTrue(profile.offline)
        do { _ = try await copy.tracks(favorites: false); XCTFail() }
        catch let error as URLError { XCTAssertEqual(error.code, .notConnectedToInternet) }
        do { _ = try await copy.downloadRequest(song); XCTFail() }
        catch let error as URLError { XCTAssertEqual(error.code, .notConnectedToInternet) }
        XCTAssertThrowsError(try copy.stream(song))
        XCTAssertEqual(calls.count, 3)
        phone.policy.offlineOnly = false
        XCTAssertNoThrow(try copy.stream(song))
        let state = try await copy.conversionState()
        XCTAssertEqual(state, "original")
        phone.policy.offlineOnly = true
        try await phone.revoke()
        XCTAssertEqual(calls.count, 5)
        XCTAssertEqual(calls.last?.url?.absoluteString, server + "/api/v3/auth/logout")
    }

    func testCachedProfileKeepsReadsOpenAndOnlyRecoversOnThisSession() async throws {
        var status = 503
        let client = try DroppedNeedle(address: server, clientID: "otohari", fetch: { _, _ in
            Reply(status: status, data: Data(#"{"id":"listener"}"#.utf8))
        }, now: { 0 }, wait: { _ in })
        let phone = DroppedNeedle.LibrarySession(client: client, token: "first", device: "Phone")
        let copy = phone
        phone.policy.usingCachedProfile(true)
        XCTAssertTrue(copy.policy.deferHistory)
        XCTAssertFalse(copy.offlineOnly)
        do { _ = try await phone.homeScope(); XCTFail() } catch {}
        status = 200
        _ = try await DroppedNeedle.LibrarySession(client: client, token: "second", device: "Phone").homeScope()
        XCTAssertTrue(copy.policy.deferHistory)
        let recovered = expectation(description: "One successful read wakes this listener")
        recovered.assertForOverFulfill = true
        phone.policy.observeHistory { recovered.fulfill() }
        _ = try await copy.homeScope()
        _ = try await phone.homeScope()
        await fulfillment(of: [recovered], timeout: 1)
        XCTAssertFalse(phone.policy.deferHistory)
        phone.policy.offlineOnly = true
        phone.policy.usingCachedProfile(true)
        phone.policy.offlineOnly = false
        XCTAssertFalse(copy.policy.deferHistory)
    }

    func testGoingOfflineWhileAwaitingPermissionStopsTheFileRequest() async throws {
        var policy: DroppedNeedle.NetworkPolicy?
        let client = try DroppedNeedle(address: server, clientID: "otohari", fetch: { request, _ in
            XCTAssertTrue(request.url?.path.hasSuffix("/download/access") == true)
            policy?.offlineOnly = true
            return Reply(status: 200, data: Data(#"{"allowed":true}"#.utf8))
        }, now: { 0 }, wait: { _ in })
        let phone = DroppedNeedle.LibrarySession(client: client, token: "test", device: "Phone")
        policy = phone.policy
        let song = Track(id: "a", title: "Song", artistName: "Artist", albumId: "same", albumTitle: "Album")
        do { _ = try await phone.downloadRequest(song); XCTFail() }
        catch let error as URLError { XCTAssertEqual(error.code, .notConnectedToInternet) }
    }

    func testRecentlyPlayedUsesOnlyCompletedFilesAndKeepsAlbumOrder() async throws {
        let phone = try await fixture(providers, challenge, token).link(name: "Phone") { _ in }
        phone.policy.offlineOnly = true
        let songs = ["a","b","c"].map { id -> Track in
            var track = Track(id: id, title: "Song", artistName: "Artist", albumId: id == "c" ? "other" : "album", albumTitle: "Album")
            track.trackNumber = id == "a" ? 2 : 1
            return track
        }
        let saved = DownloadedLibrary(songs, index: nil, feedback: FeedbackLedger(), played: ["missing","a","c","a"])
        let layout = HomeLayout(pins: [], shelves: [.played, .listens])
        XCTAssertEqual(saved.contents(.played).songs.map(\.id), ["a","c"])
        let home = saved.home(layout)
        XCTAssertEqual(home.first?.page?.picks.map { $0.tracks.map(\.id) }, [["b","a"],["c"]])
        XCTAssertEqual(home[1].files?.songs().map(\.id), ["a","c"])
        let folders = try await QuickMusic.files().load(phone, layout: layout, downloads: saved)
        let rows = try await XCTUnwrap(folders.first?.folder).load(phone, layout: layout, downloads: saved)
        XCTAssertEqual(rows.compactMap { $0.selection?.song.id }, ["a","c"])
        XCTAssertTrue(rows.allSatisfy { $0.selection?.downloaded == true })
        XCTAssertEqual(calls.count, 3)
    }

    func testCarOfflineRootAndOldLibraryShortcutUseFiles() async throws {
        let phone = try await fixture(providers, challenge, token).link(name: "Phone") { _ in }
        let song = Track(id: "a", title: "Song", artistName: "Artist", albumId: "same", albumTitle: "Album")
        let saved = DownloadedLibrary([song], index: nil, feedback: FeedbackLedger())
        let layout = HomeLayout(pins: [], shelves: [.favorites])
        phone.policy.offlineOnly = true
        let roots = QuickMusic.carRoots(limit: 4, downloads: true, offlineOnly: true)
        XCTAssertEqual(roots.map(\.title), ["Downloads"])
        XCTAssertTrue(QuickMusic.carRoots(limit: 4, downloads: false, offlineOnly: true).isEmpty)
        let fresh = try await XCTUnwrap(roots.first?.folder).load(phone, layout: layout, downloads: saved)
        let stale = try await QuickMusic.library.load(phone, layout: layout, downloads: saved)
        XCTAssertEqual(fresh.map(\.title), stale.map(\.title))
        let rows = try await QuickMusic.files(.tracks).load(phone, layout: layout, downloads: saved)
        XCTAssertTrue(try XCTUnwrap(rows.first?.selection).downloaded)
        XCTAssertEqual(calls.count, 3)
    }
}
