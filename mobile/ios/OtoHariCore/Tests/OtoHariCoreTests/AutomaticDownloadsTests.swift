import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore
@testable import OtoHariPlayback

private let row = #"{"id":"song","title":"Song","artist_name":"Band","album_id":"album","album_title":"Album"}"#
private let one = #"{"items":[\#(row)],"total":1}"#
private let first = #"{"items":[\#(row)],"next":"two+2","total":2}"#
private let last = #"{"items":[\#(row.replacingOccurrences(of: "song", with: "other"))],"total":2}"#
private let detail = """
    {"id":"p","name":"List","is_owner":true,"is_redacted":false,"track_count":2,"tracks":[
    {"position":0,"id":"a","track_name":"Song","artist_name":"Band","album_name":"Album","source_type":"local","track_source_id":"song"},
    {"position":1,"id":"b","track_name":"Song","artist_name":"Band","album_name":"Album","source_type":"local","track_source_id":"song"}]}
    """

final class AutomaticDownloadsClientTests: ClientFixture {
    private var earlierFilter: [String: Any] {
        ["kind": "filter", "group": "songs", "name": "Mix", "id": "library-filter-12345678-1234-4234-8234-123456789abc",
         "filters": ["sort": "title", "order": "asc"]]
    }

    func testEarlierSettingsMergeOnlyAfterReview() throws {
        let options: [String: Any] = ["autoDownload": "playlist:cA", "downloadMiB": 1024, "unmeteredOnly": false,
           "offlinePins": [["kind":"playlist","id":"p","name":"Copy"], ["kind":"artist","id":"a","name":"Band"],
                           ["kind":"recent","id":"recent","name":"Recent"]]]
        let index: [String: Any] = ["options": options, "excluded": ["song"]]
        let rules = try XCTUnwrap(EarlierDownloadRules.read(owner: "owner", index: index, filters: []))
        XCTAssertNotEqual(rules, try EarlierDownloadRules.read(owner: "other", index: index, filters: []))
        XCTAssertNotEqual(rules, try EarlierDownloadRules.read(owner: "owner", index: ["options": options], filters: []))
        var draft = DownloadPolicy()
        draft.sources = [.recent]
        draft.waveforms = true
        let next = try XCTUnwrap(rules.merged(draft))
        XCTAssertEqual(next.sources.map(\.id), ["recent:", "playlist:p", "artist:a"])
        XCTAssertTrue(next.waveforms && !next.unmetered && !next.background && next.limitMiB == 1024)
        XCTAssertEqual(draft.sources, [.recent])
        draft.sources = (0..<32).compactMap { DownloadCollection(Pin(.artist, String($0), "Artist")) }
        XCTAssertNil(rules.merged(draft))
        XCTAssertTrue(rules.applying(DownloadIndex(), downloaded: ["song"]).excluded.isEmpty)
        XCTAssertThrowsError(try EarlierDownloadRules.read(owner: "owner", index: ["options": options, "excluded": [123]], filters: []))
    }

    func testEarlierFiltersCannotWidenWhenUnsupportedOrChanged() throws {
        var exact = earlierFilter, order = earlierFilter, unknown = earlierFilter
        exact["filters"] = ["sort":"title", "order":"asc", "rating":"4", "rating_mode":"at_most",
                            "formats":"flac,mp3", "format_mode":"without"]
        order["filters"] = ["sort":"title", "order":"desc"]
        unknown["filters"] = ["sort":"title", "order":"asc", "future":"true"]
        func read(_ filters: [FilteredSection]) throws -> EarlierDownloadRules {
            try XCTUnwrap(EarlierDownloadRules.read(owner: "owner", index: ["options": ["offlinePins": [exact, order, unknown]]], filters: filters))
        }
        let rules = try read([])
        XCTAssertEqual(rules.skipped, 2)
        var section = try XCTUnwrap(rules.sources.first?.importedFilter)
        XCTAssertTrue(section.rules.filter.atMost && section.rules.filter.rating == 4)
        section.home = SectionSlot()
        let linked = try read([section])
        XCTAssertEqual(linked.sources.count, 1)
        XCTAssertNil(linked.sources.first?.importedFilter)
        section.query = "new"
        XCTAssertEqual(try read([section]).skipped, 3)
    }

    func testStandaloneEarlierFilterSurvivesReloadAndHonorsRemovedSongs() async throws {
        let saved: [String: Any] = ["options": ["offlinePins": [earlierFilter]], "excluded": ["song"]]
        let rules = try XCTUnwrap(EarlierDownloadRules.read(owner: "owner", index: saved, filters: []))
        let index = rules.applying(DownloadIndex().editing(try XCTUnwrap(rules.merged(DownloadPolicy()))), downloaded: [])
        let restored = try JSONDecoder().decode(DownloadIndex.self, from: index.encodedForStorage())
        XCTAssertEqual(index, restored)
        let api = try fixture(providers, challenge, token, one)
        let session = try await api.link(name: "Phone") { _ in }
        let plan = try await session.downloadPlan(restored, lists: [])
        XCTAssertFalse(plan.incomplete)
        XCTAssertTrue(plan.wanted.isEmpty)
        XCTAssertEqual(plan.index.members.values.first, ["song"])
        XCTAssertNotNil(plan.index.policy.sources.first?.importedFilter)
    }

    func testBackgroundRefreshRequiresExplicitOptInAndEligibleNetwork() throws {
        var policy = DownloadPolicy()
        policy.background = true
        XCTAssertFalse(policy.scheduled)
        policy.sources = [.recent]
        var index = DownloadIndex().editing(policy)
        index.members[DownloadCollection.recent.id] = ["song"]
        index.refreshed = 1000
        let saved = try JSONDecoder().decode(DownloadIndex.self, from: index.encodedForStorage())
        let due = 1000 + DownloadIndex.refreshInterval
        XCTAssertEqual(saved, index)
        XCTAssertFalse(saved.backgroundDue(now: due - 1, pauseUntil: 0, online: true, unmetered: true))
        XCTAssertFalse(saved.backgroundDue(now: due, pauseUntil: due + 1, online: true, unmetered: true))
        XCTAssertFalse(saved.backgroundDue(now: due, pauseUntil: 0, online: false, unmetered: true))
        XCTAssertFalse(saved.backgroundDue(now: due, pauseUntil: 0, online: true, unmetered: false))
        XCTAssertTrue(saved.backgroundDue(now: due, pauseUntil: due, online: true, unmetered: true))
        policy.unmetered = false
        XCTAssertTrue(saved.editing(policy).backgroundDue(now: due, pauseUntil: 0, online: true, unmetered: false))
        policy.sources.removeAll()
        XCTAssertFalse(saved.editing(policy).backgroundDue(now: due, pauseUntil: 0, online: true, unmetered: true))
        XCTAssertTrue(saved.due(now: 1, pauseUntil: 0))
    }

    func testAudioOnlySurvivesReviewAndReloadWithoutLosingTheWaveformChoice() throws {
        var draft = DownloadPolicy()
        draft.waveforms = true
        let previous = try XCTUnwrap(EarlierDownloadRules.read(owner: "owner", index: [
            "options": ["completeDownloads": false]], filters: []))
        let merged = try XCTUnwrap(previous.merged(draft))
        XCTAssertTrue(draft.completeDownloads)
        XCTAssertFalse(merged.completeDownloads)
        XCTAssertTrue(merged.waveforms)
        let reloaded = try JSONDecoder().decode(DownloadPolicy.self, from: JSONEncoder().encode(merged))
        XCTAssertEqual(reloaded, merged)
        let wifi = try XCTUnwrap(EarlierDownloadRules.read(owner: "owner", index: [
            "options": ["unmeteredOnly": false]], filters: []))
        XCTAssertFalse(try XCTUnwrap(wifi.merged(reloaded)).completeDownloads)
        XCTAssertThrowsError(try EarlierDownloadRules.read(owner: "owner", index: [
            "options": ["completeDownloads": "false"]], filters: []))
    }

    func testExistingIndexesKeepWaveformPreparationOffUntilEnabled() throws {
        let legacy = Data(#"{"unmetered":false,"sources":[],"limitMiB":512}"#.utf8)
        var policy = try JSONDecoder().decode(DownloadPolicy.self, from: legacy)
        XCTAssertFalse(policy.unmetered)
        XCTAssertTrue(policy.completeDownloads)
        XCTAssertFalse(policy.waveforms)
        XCTAssertFalse(policy.background)
        policy.waveforms = true
        let data = try JSONEncoder().encode(policy)
        XCTAssertEqual(try JSONDecoder().decode(DownloadPolicy.self, from: data), policy)
    }

    func testOnlyOwnerResolvesMissingRowsAndOnlyConfirmedFileIDsPlay() async throws {
        let imported = detail.replacingOccurrences(of: #""source_type":"local","track_source_id":"song""#,
            with: #""source_type":"","album_id":"album""#, options: .anchored,
            range: detail.range(of: #""source_type":"local","track_source_id":"song""#))
        let links = #"{"sources":{"a":["local"],"b":["local"]}}"#
        let shared = imported.replacingOccurrences(of: "is_owner\":true", with: "is_owner\":false")
        let client = try fixture(providers, challenge, token, imported, links, detail, shared, imported, links, imported)
        let session = try await client.link(name: "TV") { _ in }
        let pin = Pin(.playlist, "p", "List")
        let resolved = try await session.open(pin)
        XCTAssertEqual(resolved.items.map(\.id), ["song", "song"])
        XCTAssertEqual(calls[4].httpMethod, "POST")
        XCTAssertTrue(calls[4].url?.path.hasSuffix("/playlists/p/resolve-sources") == true)
        let other = try await session.open(pin)
        XCTAssertEqual(other.items.map(\.id), ["song"])
        XCTAssertEqual(calls.count, 7)
        var index = DownloadIndex()
        index.policy.sources = [try XCTUnwrap(DownloadCollection(pin))]
        do { _ = try await session.downloadPlan(index, lists: []); XCTFail() } catch is PlaylistChanged {}
        XCTAssertEqual(calls.count, 10)
    }

    func testSmartDownloadRejectsTruncatedAndAmbiguousResults() async throws {
        let client = try fixture(providers, challenge, token, one, #"{"items":[],"total":3,"next_cursor":null}"#)
        let session = try await client.link(name: "Phone") { _ in }
        var index = DownloadIndex()
        index.policy.sources = [try XCTUnwrap(DownloadCollection(Pin(.smart, "s", "Rated")))]
        for _ in 0..<2 {
            do { _ = try await session.downloadPlan(index, lists: []); XCTFail() } catch is PlaylistChanged {}
        }
    }

    func testCollectionSnapshotPreservesPlaylistOrderAndUsesOneCopy() async throws {
        let list = DeviceList(title: "Test", rules: SmartRules(extras: [.genre:"Pop"]))
        let playlist = try XCTUnwrap(DownloadCollection(Pin(.playlist, "p", "List")))
        let artist = try XCTUnwrap(DownloadCollection(Pin(.artist, "band", "Band")))
        var index = DownloadIndex()
        index.policy.sources = [playlist, artist, .recent, .favorites, try XCTUnwrap(DownloadCollection(list.pin)),
                                try XCTUnwrap(DownloadCollection(Pin(.smart, "smart", "Rated")))]
        index.excluded = ["other"]
        let api = try fixture(providers, challenge, token, detail, first, last, one, one, one, String(one.dropLast()) + #","next_cursor":null}"#)
        let session = try await api.link(name: "Phone") { _ in }
        let plan = try await session.downloadPlan(index, lists: [list])
        XCTAssertEqual(plan.wanted.map(\.id), ["song"])
        XCTAssertEqual(plan.index.members[playlist.id], ["song","song"])
        XCTAssertEqual(plan.index.members[artist.id], ["song","other"])
        let urls = calls.dropFirst(3).compactMap { $0.url?.absoluteString }
        XCTAssertTrue(urls[1].contains("artist_id=band"))
        XCTAssertTrue(urls[2].contains("after=two%2B2"))
        XCTAssertTrue(urls[3].contains("limit=25"))
        XCTAssertTrue(urls[4].contains("favorites=true"))
        XCTAssertTrue(urls[5].contains("genre=Pop"))
        XCTAssertTrue(urls[6].contains("/smart-playlists/smart/tracks"))
        let device = try XCTUnwrap(DownloadCollection(list.pin))
        XCTAssertEqual(plan.index.deviceRules?[device.id], list.rules)
        let cleared = plan.index.editing(DownloadPolicy())
        XCTAssertTrue(cleared.members.isEmpty)
        XCTAssertNil(cleared.deviceRules?[device.id])
    }

    func testManualAlbumChecksEveryPageBeforeSaving() async throws {
        let album = Pin(.album, "album", "Album")
        let song = Track(id: "song", title: "Song", artistName: "Band", albumId: "album", albumTitle: "Album")
        let api = try fixture(providers, challenge, token, first, last, first, one, first, first,
                              last.replacingOccurrences(of: "2}", with: "1}"),
                              one.replacingOccurrences(of: #""album""#, with: #""another""#))
        let session = try await api.link(name: "Phone") { _ in }
        let songs = try await session.albumDownloadTracks(album, loaded: [song])
        XCTAssertEqual(songs.map(\.id), ["song", "other"])
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.url?.query?.contains("album_id=album") == true })
        XCTAssertTrue(calls.last?.url?.query?.contains("after=two") == true)
        for _ in 0..<4 {
            do { _ = try await session.albumDownloadTracks(album, loaded: [song]); XCTFail() } catch is PlaylistChanged {}
        }
        XCTAssertEqual(calls.count, 11)
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testRemovedDeviceListDoesNotBlockOtherSourcesOrAuthorizePruning() async throws {
        let api = try fixture(providers, challenge, token, one)
        let session = try await api.link(name: "Phone") { _ in }
        let list = DeviceList(title: "Gone", rules: SmartRules(extras: [.genre:"Pop"]))
        let device = try XCTUnwrap(DownloadCollection(list.pin))
        var index = DownloadIndex()
        index.policy.sources = [device, .recent]
        index.members[device.id] = ["old"]
        let plan = try await session.downloadPlan(index, lists: [])
        XCTAssertTrue(plan.incomplete)
        XCTAssertEqual(plan.index.members[device.id], ["old"])
        XCTAssertEqual(plan.wanted.map(\.id), ["song"])
        let song = Track(id: "old", title: "Song", artistName: "Band", albumId: "a", albumTitle: "Album")
        let saved = SavedTrack(track: song, file: FileManager.default.temporaryDirectory, bytes: 200, automatic: true)
        XCTAssertTrue(DownloadBatch(plan, saved: [saved], queued: []).obsolete.isEmpty)
    }

    func testIncompleteAndChangingSourcesCannotAuthorizePruning() async throws {
        let api = try fixture(providers, challenge, token, first, one, last, first, first, one,
                              detail.replacingOccurrences(of: "local", with: "remote"))
        let session = try await api.link(name: "Phone") { _ in }
        var index = DownloadIndex()
        index.policy.sources = [try XCTUnwrap(DownloadCollection(Pin(.artist, "band", "Band")))]
        for _ in 0..<3 {
            do { _ = try await session.downloadPlan(index, lists: []); XCTFail() } catch is PlaylistChanged {}
        }
        index.policy.sources = [try XCTUnwrap(DownloadCollection(Pin(.album, "wrong", "Wrong")))]
        do { _ = try await session.downloadPlan(index, lists: []); XCTFail() } catch is PlaylistChanged {}
        index.policy.sources = [try XCTUnwrap(DownloadCollection(Pin(.playlist, "p", "List")))]
        let plan = try await session.downloadPlan(index, lists: [])
        XCTAssertTrue(plan.incomplete)
        let song = Track(id: "song", title: "Song", artistName: "Band", albumId: "a", albumTitle: "Album")
        let saved = SavedTrack(track: song, file: FileManager.default.temporaryDirectory, bytes: 200, automatic: true)
        XCTAssertTrue(DownloadBatch(plan, saved: [saved], queued: []).obsolete.isEmpty)
    }
}

final class AutomaticDownloadsTests: XCTestCase {
    private func track(_ id: String) -> Track {
        Track(id: id, title: "Song", artistName: "Band", albumId: "a", albumTitle: "Album")
    }

    func testTrimRespectsManualAndQueuedSongsAndBudget() {
        var index = DownloadIndex()
        index.policy.limitMiB = 128
        let dir = FileManager.default.temporaryDirectory
        let manual = SavedTrack(track: track("manual"), file: dir, bytes: 999999999, automatic: false)
        let queued = SavedTrack(track: track("queued"), file: dir, bytes: 100, automatic: true)
        let over = SavedTrack(track: track("song"), file: dir, bytes: index.policy.bytes, automatic: true)
        let plan = DownloadPlan(index: index, wanted: [over.track, manual.track, track("new")], incomplete: false)
        let batch = DownloadBatch(plan, saved: [manual, queued, over], queued: ["queued"])
        XCTAssertEqual(batch.obsolete, [over])
        XCTAssertEqual(batch.remaining, index.policy.bytes - 100)
        XCTAssertEqual(batch.missing.map(\.id), ["new"])
        XCTAssertTrue(batch.limited)
    }

    func testOriginAndExclusionsSurviveRestartAndPromotionProtectsFromStaleCleanup() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let file = dir.appendingPathComponent("part")
        let folder = dir.appendingPathComponent("music")
        let store = OfflineLibrary(directory: folder)
        try (Data("fLaC".utf8) + Data(count: 128)).write(to: file)
        var index = DownloadIndex()
        index.policy.sources = [.favorites]
        index.excluded = ["other"]
        index.members = [DownloadCollection.favorites.id: ["song"]]
        try await store.saveIndex(index)
        do {
            _ = try await store.store(track("song"), from: file, expected: 132, automaticBudget: 128)
            XCTFail()
        } catch is DownloadLimit {}
        let empty = await store.scan()
        XCTAssertTrue(empty.isEmpty)
        let saved = try await store.store(track("song"), from: file, expected: 132, automaticBudget: 132)
        let cold = OfflineLibrary(directory: folder)
        let restored = try await cold.loadIndex()
        let songs = await cold.scan()
        XCTAssertEqual(songs, [saved])
        XCTAssertTrue(saved.automatic)
        XCTAssertEqual(restored, index)
        let other = try await OfflineLibrary(directory: dir.appendingPathComponent("other")).loadIndex()
        XCTAssertTrue(other.policy.sources.isEmpty)
        try await cold.makeManual(saved)
        let manual = await store.scan()
        XCTAssertEqual(manual.first?.automatic, false)
        do { try await store.removeAutomatic(saved); XCTFail() } catch DNError.invalidResponse {}
        XCTAssertTrue(FileManager.default.fileExists(atPath: saved.file.path))
        try await store.clear()
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.path))
    }
}
