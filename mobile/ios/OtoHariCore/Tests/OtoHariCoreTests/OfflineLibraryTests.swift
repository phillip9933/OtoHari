import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class OfflineLibraryClientTests: ClientFixture {
    func testPlayOrderRequiresCompletePagesAndMatchesUniqueIDs() async throws {
        let first = #"{"items":[{"id":"id:2","title":"Song","album_id":"album","artist_name":"Band","album_title":"A"}],"play_stats":{"id:2":{"play_count":3,"last_played":130},"other":{"play_count":8,"last_played":191}},"next":"p+1"}"#
        let last = #"{"items":[],"play_stats":{}}"#
        let old = #"{"items":[]}"#
        let duplicate = first.replacingOccurrences(of: #","next":"p+1""#, with: "")
        let session = try await fixture(providers, challenge, token, first, last, first, duplicate, first, old, old).link(name: "phone") { _ in }
        let song = Track(id: "id:2", title: "Song", artistName: "Band", albumId: "album", albumTitle: "A")
        let batch = LibraryDetails.batches([song])[0]
        let result = try await batch.played(session)
        XCTAssertEqual(result, ["id:2": 130])
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("after=p"))
        let ambiguous = try await batch.played(session)
        XCTAssertTrue(ambiguous.isEmpty)
        do { _ = try await batch.played(session); XCTFail("Unsupported stats should keep the previous snapshot") }
        catch is HistoryUnavailable {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" && $0.url!.absoluteString.contains("include_play_stats=true") })
        _ = try await batch.resolve(session)
        XCTAssertFalse(calls.last!.url!.absoluteString.contains("include_play_stats"))
    }

    func testRecentDownloadsSurviveRestartAndRemainLocalToEachCopy() async throws {
        let files = FileManager.default
        let directory = files.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try files.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? files.removeItem(at: directory) }
        let root = directory.appendingPathComponent("one")
        let store = OfflineLibrary(directory: root)
        func save(_ id: String) async throws -> SavedTrack {
            let temp = directory.appendingPathComponent("part")
            try (Data("fLaC".utf8) + Data(count: 1024)).write(to: temp)
            let track = Track(id: id, title: "Song", artistName: "Artist", albumId: "a", albumTitle: "Album")
            return try await store.store(track, from: temp, expected: 1028)
        }
        let a = try await save("id:2")
        let b = try await save("b")
        let count = try await store.savePlayed(["id:2": a, "b": b], times: ["id:2": 38, "b": 90])
        XCTAssertEqual(count, 2)
        let cold = OfflineLibrary(directory: root)
        let order = try await cold.loadPlayed(cold.scan())
        XCTAssertEqual(order, ["b","id:2"])
        let text = try String(contentsOf: root.appendingPathComponent("recent-downloads.json"), encoding: .utf8)
        XCTAssertFalse(text.contains("id:2"))
        let other = try await OfflineLibrary(directory: directory.appendingPathComponent("two")).loadPlayed([])
        XCTAssertNil(other)
        try await cold.remove(b)
        _ = try await save("b")
        let changed = try await cold.loadPlayed(cold.scan())
        XCTAssertEqual(changed, ["id:2"])
        try await cold.clearPlayed()
        let songs = await cold.scan()
        let cleared = try await cold.loadPlayed(songs)
        XCTAssertNil(cleared)
        XCTAssertEqual(songs.count, 2)
    }

    func testDownloadedHistoryIsBoundedAndDamageDoesNotHideSongs() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let store = OfflineLibrary(directory: folder)
        let part = folder.appendingPathComponent("partial")
        var songs = [String: SavedTrack]()
        var times = [String: Double]()
        for i in 1...101 {
            let track = Track(id: String(i), title: "Song", artistName: "Artist", albumId: "a", albumTitle: "Album")
            try (Data("fLaC".utf8) + Data(count: 12)).write(to: part)
            songs[track.id] = try await store.store(track, from: part, expected: 16)
            times[track.id] = Double(i)
        }
        let count = try await store.savePlayed(songs, times: times)
        XCTAssertEqual(count, 100)
        let order = try await store.loadPlayed(store.scan())
        XCTAssertEqual(order, (2...101).reversed().map(String.init))
        try Data(count: 16385).write(to: folder.appendingPathComponent("recent-downloads.json"))
        let all = await store.scan()
        XCTAssertEqual(all.count, 101)
        do { _ = try await store.loadPlayed(all); XCTFail("Oversized history accepted") }
        catch DNError.invalidResponse {}
        try await store.clearPlayed()
        let cleared = try await store.loadPlayed(all)
        XCTAssertNil(cleared)
    }

    func testInterruptedAlbumReadDoesNotReturnPartialDetails() async throws {
        let song = Track(id: "id:2", title: "Old", artistName: "Band", albumId: "a", albumTitle: "Album")
        let page = #"{"items":[{"id":"id:2","title":"New","album_id":"a","artist_name":"Band","album_title":"Album"}],"next":"more"}"#
        let session = try await fixture(providers, challenge, token, page, "{").link(name: "phone") { _ in }
        do {
            _ = try await LibraryDetails.batches([song])[0].resolve(session)
            XCTFail("Expected an interrupted album read")
        } catch { }
        XCTAssertEqual(calls.count, 5)
        XCTAssertTrue(calls.last!.url!.absoluteString.contains("after=more"))
    }

    func testDetailBatchesRequireUniqueIdsAcrossPagesAndKeepOldTags() async throws {
        let session = try await fixture(providers, challenge, token,
            #"{"items":[{"id":"one","album_id":"a","artist_name":"Guest","album_title":"Album","title":"Song","artist_id":"lead","album_artist_id":"group","date_added":234.0},{"id":"two","album_id":"a","artist_name":"Guest","album_title":"Album","title":"Song","artist_id":"lead","album_artist_id":"group","date_added":234.0},{"id":"three","album_id":"wrong","artist_name":"Guest","album_title":"Album","title":"Song","artist_id":"lead","album_artist_id":"group","date_added":234.0}],"next":"more"}"#,
            #"{"items":[{"id":"two","album_id":"a","artist_name":"Guest","album_title":"Album","title":"Song","artist_id":"lead","album_artist_id":"group","date_added":234.0},{"id":"four","album_id":"a","artist_name":"Guest","album_title":"Album","title":"Song","artist_id":"lead","album_artist_id":"group","date_added":234.0}]}"#,
            #"{"items":[{"id":"other","album_id":"a","artist_name":"Guest","album_title":"Album","title":"Song","artist_id":"lead","album_artist_id":"group","date_added":234.0},{"id":"old","album_id":"a","artist_name":"Guest","album_title":"Album","title":"Song","artist_id":"lead","album_artist_id":"group","date_added":234.0}]}"#).link(name: "phone") { _ in }
        let album = ["one", "two", "three", "four"].map {
            Track(id: $0, title: "Old", artistName: "Band", albumId: "a", albumTitle: "",
                  loudness: Loudness(trackGain: -3), seed: RadioSeed(["genre": "Folk"]), durationSeconds: 14, year: 1983, format: "mp3")
        }
        let groups = LibraryDetails.batches(album + [Track(id: "old", title: "Older", artistName: "Band", albumId: "", albumTitle: "")])
        XCTAssertEqual(groups.count, 2)
        let result = try await groups[0].resolve(session)
        XCTAssertEqual(Set(result.keys), ["one", "four"])
        let first = try XCTUnwrap(result["one"])
        XCTAssertEqual(first.artistId, "lead")
        XCTAssertEqual(first.albumArtistId, "group")
        XCTAssertEqual(first.dateAdded, 234)
        XCTAssertEqual(first.durationSeconds, 14)
        XCTAssertEqual(first.seed?.genre, "Folk")
        XCTAssertEqual(first.year, 1983)
        XCTAssertEqual(first.format, "mp3")
        XCTAssertEqual(first.loudness.trackGain, -3)
        let legacy = try await groups[1].resolve(session)
        XCTAssertEqual(legacy["old"]?.albumId, "a")
        XCTAssertTrue(calls[3].url!.absoluteString.contains("album_id=a"))
        XCTAssertTrue(calls[4].url!.absoluteString.contains("after=more"))
        XCTAssertTrue(calls[5].url!.absoluteString.contains("q=Older"))
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" && $0.url!.path.hasSuffix("/library/tracks") })
    }
}

final class OfflineLibraryTests: XCTestCase {
    func testRetryOnlyLastAttemptedFailuresStillInTheManualQueue() {
        let paused = Track(id: "paused", title: "Pending", artistName: "Band", albumId: "a", albumTitle: "Album")
        var failures = ManualDownloadFailures()
        let pending = [paused, song]
        XCTAssertTrue(failures.remaining(pending).isEmpty)
        failures.record(song)
        XCTAssertEqual(failures.remaining(pending + [song]), [song])
        XCTAssertTrue(failures.remaining([paused]).isEmpty)
        XCTAssertTrue(failures.remaining(pending).isEmpty)
        failures.record(song)
        failures.begin()
        XCTAssertTrue(failures.remaining(pending).isEmpty)
    }

    func testSelectedCopiesBindToCurrentFileAndOrigin() throws {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let manual = SavedTrack(track: song, file: file, bytes: 100, automatic: false)
        let track = Track(id: "other", title: "Song", artistName: "Band", albumId: "a", albumTitle: "Album")
        let automatic = SavedTrack(track: track, file: file.appendingPathComponent("other"), bytes: 100, automatic: true)
        let local = [song.id: manual, track.id: automatic]
        XCTAssertNil(SavedCopyBatch([], local: local))
        XCTAssertNil(SavedCopyBatch([song, track], local: [song.id: manual]))
        XCTAssertFalse(try XCTUnwrap(SavedCopyBatch([song], local: local)).canKeep)
        let selected = try XCTUnwrap(SavedCopyBatch([track, song, track], local: local))
        XCTAssertEqual(selected.files, [automatic, manual])
        XCTAssertTrue(selected.canKeep)
        XCTAssertTrue(selected.current(in: local))
        XCTAssertFalse(selected.current(in: [song.id: manual]))
        let promoted = SavedTrack(track: track, file: automatic.file, bytes: 100, automatic: false)
        XCTAssertFalse(selected.current(in: [song.id: manual, track.id: promoted]))
        let replacement = SavedTrack(track: song, file: file.appendingPathComponent("new"), bytes: 100, automatic: false)
        XCTAssertFalse(selected.current(in: [song.id: replacement, track.id: automatic]))
    }

    private let song = Track(id: "id:2", title: "A / B", artistName: "Band", albumId: "a", albumTitle: "Album")

    func testCachedSmartOrderRequiresSameSessionAndRules() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let store = OfflineLibrary(directory: folder)
        let list = DeviceList(title: "Test", rules: SmartRules(extras: [.genre: "Rock"]))
        let tracks = [song, Track(id: "a", title: "Song", artistName: "Artist", albumId: "b", albumTitle: "Album")]
        try await store.rememberMatches(list, songs: tracks)
        let cold = OfflineLibrary(directory: folder)
        let kept = await cold.matches(DeviceList(id: list.id, title: "Renamed", rules: list.rules))
        XCTAssertEqual(kept, ["id:2", "a"])
        let changed = await cold.matches(DeviceList(id: list.id, title: "Test", rules: SmartRules(extras: [.genre: "Soul"])))
        XCTAssertTrue(changed.isEmpty)
        let other = await OfflineLibrary(directory: folder.appendingPathComponent("other")).matches(list)
        XCTAssertTrue(other.isEmpty)
        let saved = await cold.scan()
        XCTAssertTrue(saved.isEmpty)
        try await store.rememberMatches(list, songs: [])
        let empty = await cold.matches(list)
        XCTAssertTrue(empty.isEmpty)
        for _ in 0..<17 { try await store.rememberMatches(DeviceList(title: "Another", rules: list.rules), songs: tracks) }
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: folder.path).count, 16)
        try await store.clear()
        try await store.rememberMatches(list, songs: tracks)
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.path))
    }

    func testExplicitSavePromotesExistingCopiesAndJournalsOnlyMissing() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let root = directory.appendingPathComponent("songs")
        let store = OfflineLibrary(directory: root)
        let file = directory.appendingPathComponent("part")
        func item(_ id: String) -> Track {
            Track(id: id, title: "Song", artistName: "Band", albumId: "a", albumTitle: "Album")
        }
        for id in ["manual", "cached", "auto"] {
            try (Data("fLaC".utf8) + Data(count: 1024)).write(to: file)
            _ = try await store.store(item(id), from: file, expected: 1028,
                                      automaticBudget: id == "auto" ? 1028 : nil, cached: id == "cached")
        }
        let rows = await store.scan()
        let local = Dictionary(uniqueKeysWithValues: rows.map { ($0.track.id, $0) })
        _ = try await store.manualQueue(completed: [], adding: [item("paused")])
        let batch = try await store.prepareManual(rows.map(\.track) + [item("new"), item("new")], local: local)
        XCTAssertEqual(batch, [item("new")])
        let cold = OfflineLibrary(directory: root)
        let pending = try await cold.manualQueue(completed: Set(local.keys))
        XCTAssertEqual(pending, [item("paused"), item("new")])
        let retained = await cold.scan()
        XCTAssertEqual(retained.count, 3)
        XCTAssertTrue(retained.allSatisfy { !$0.cached && !$0.automatic })
        do {
            _ = try await cold.prepareManual((0...10000).map { item("large\($0)") }, local: [:])
            XCTFail("A transfer needs a durable journal")
        } catch {}
        let preserved = try await cold.manualQueue(completed: Set(local.keys))
        XCTAssertEqual(preserved, pending)
    }

    func testManualRecoverySkipsCompletedFilesAfterColdStart() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let root = directory.appendingPathComponent("first")
        let store = OfflineLibrary(directory: root)
        let next = Track(id: "second", title: "Second", artistName: "Band", albumId: "a", albumTitle: "Album", durationSeconds: 172)
        let plan = try await store.manualQueue(completed: [], adding: [song, next, song])
        XCTAssertEqual(plan, [song, next])
        let file = directory.appendingPathComponent("part")
        try (Data("fLaC".utf8) + Data(count: 1024)).write(to: file)
        let saved = try await store.store(song, from: file, expected: 1028)
        let cold = OfflineLibrary(directory: root)
        await cold.discardPartial()
        let completed = Set(await cold.scan().map(\.track.id))
        let pending = try await cold.manualQueue(completed: completed)
        XCTAssertEqual(pending, [next])
        let other = OfflineLibrary(directory: directory.appendingPathComponent("other"))
        let missing = try await other.manualQueue(completed: [])
        XCTAssertTrue(missing.isEmpty)
        do {
            _ = try await cold.manualQueue(completed: [], adding: [
                Track(id: "../bad", title: "Bad", artistName: "", albumId: "", albumTitle: "")])
            XCTFail("Invalid ID accepted")
        } catch {}
        let third = Track(id: "third", title: "Three", artistName: "", albumId: "", albumTitle: "")
        let appended = try await cold.manualQueue(completed: completed, adding: [next, third])
        XCTAssertEqual(appended, [next, third])
        try await cold.discardManualQueue()
        let empty = try await cold.manualQueue(completed: [])
        XCTAssertTrue(empty.isEmpty)
        let retained = await cold.scan()
        XCTAssertEqual(retained, [saved])
        _ = try await cold.manualQueue(completed: completed, adding: [next])
        try await cold.clear()
        let erased = try await OfflineLibrary(directory: root).manualQueue(completed: [])
        XCTAssertTrue(erased.isEmpty)
    }

    func testDamagedRecoveryListIsPreservedUntilExplicitlyDiscarded() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let file = root.appendingPathComponent("manual-v1.json")
        let bad = Data("broken".utf8)
        try bad.write(to: file)
        let store = OfflineLibrary(directory: root)
        do {
            _ = try await store.manualQueue(completed: [], adding: [song])
            XCTFail("Damaged state overwritten")
        } catch {}
        XCTAssertEqual(try Data(contentsOf: file), bad)
        try await store.discardManualQueue()
        let recovered = try await store.manualQueue(completed: [], adding: [song])
        XCTAssertEqual(recovered, [song])
    }

    func testDetailsPreserveAudioAndRejectStaleOrWrongFile() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let file = directory.appendingPathComponent("part")
        let library = directory.appendingPathComponent("first")
        let store = OfflineLibrary(directory: library)
        let audio = Data("fLaC".utf8) + Data(count: 1024)
        try audio.write(to: file)
        let saved = try await store.store(song, from: file, expected: 1028, automaticBudget: 1028)
        try await store.saveWaveform(Array(repeating: 0.5, count: 112), for: saved)
        for bad in [Track(id: "wrong", title: "Song", artistName: "Band", albumId: "a", albumTitle: ""),
                    Track(id: song.id, title: "Song", artistName: "Band", albumId: "wrong", albumTitle: ""),
                    Track(id: song.id, title: String(repeating: "x", count: 66000), artistName: "Band", albumId: "a", albumTitle: "")] {
            do { try await store.refreshDetails(saved, updated: bad); XCTFail() } catch {}
            let current = await store.scan()
            XCTAssertEqual(current, [saved])
        }
        var fresh = song
        fresh.artistId = "guest"
        fresh.albumArtistId = "band"
        fresh.dateAdded = 100
        fresh.year = 1999
        fresh.format = "flac"
        try await store.refreshDetails(saved, updated: fresh)
        do { try await store.refreshDetails(saved, updated: song); XCTFail() } catch {}
        let cold = OfflineLibrary(directory: library)
        let restored = await cold.scan()
        XCTAssertEqual(restored, [SavedTrack(track: fresh, file: saved.file, bytes: 1028, automatic: true)])
        let peaks = await cold.savedWaveform(saved)
        XCTAssertEqual(peaks?.count, 112)
        XCTAssertEqual(try Data(contentsOf: saved.file), audio)
    }

    func testCommitAndColdStart() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let file = directory.appendingPathComponent("part")
        let library = directory.appendingPathComponent("first")
        let store = OfflineLibrary(directory: library)
        try (Data("fLaC".utf8) + Data(count: 1024)).write(to: file)
        let saved = try await store.store(song, from: file, expected: 1028)
        let restored = await OfflineLibrary(directory: library).scan()
        let other = await OfflineLibrary(directory: directory.appendingPathComponent("second")).scan()
        XCTAssertEqual(restored, [saved])
        XCTAssertTrue(other.isEmpty)
        try Data([1]).write(to: saved.file)
        let damaged = await store.scan()
        XCTAssertTrue(damaged.isEmpty)
        try await store.remove(saved)
        XCTAssertFalse(FileManager.default.fileExists(atPath: saved.file.path))
    }

    func testRejectsUnknownAudioAndIncompleteDownloads() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let file = directory.appendingPathComponent("part")
        let store = OfflineLibrary(directory: directory.appendingPathComponent("test"))
        try Data(count: 32).write(to: file)
        for length: Int64 in [-1, 0, 32, 33, Int64.max] {
            do { _ = try await store.store(song, from: file, expected: length); XCTFail("Invalid song was committed") }
            catch DNError.invalidResponse {}
        }
        let saved = await store.scan()
        XCTAssertTrue(saved.isEmpty)
    }

    func testCompanionsStayWithSongAndAccount() async throws {
        let files = FileManager.default
        let directory = files.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try files.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? files.removeItem(at: directory) }
        let root = directory.appendingPathComponent("one")
        let store = OfflineLibrary(directory: root)
        let other = OfflineLibrary(directory: directory.appendingPathComponent("two"))
        func save(_ track: Track) async throws -> SavedTrack {
            let temp = directory.appendingPathComponent("part")
            try (Data("fLaC".utf8) + Data(count: 1024)).write(to: temp)
            return try await store.store(track, from: temp, expected: 1028)
        }
        let first = try await save(song)
        let second = try await save(Track(id: "b", title: "B", artistName: "", albumId: "a", albumTitle: "Album"))
        let cover = Data([3, 2, 1])
        try await store.saveCover(cover, for: first)
        try await store.saveLyrics([LyricLine(text: "🎵 <00:01.2>A", start: 1), LyricLine(text: "B", start: nil)], for: first)
        let peaks = (0..<112).map { Float($0) / 111 }
        try await store.saveWaveform(peaks, for: first)
        do { try await store.saveWaveform([0], for: first); XCTFail("Too short") } catch DNError.invalidResponse {}
        do { try await store.saveWaveform([Float](repeating: .nan, count: 112), for: first); XCTFail("Invalid") }
        catch DNError.invalidResponse {}
        let loaded = await OfflineLibrary(directory: root).savedWaveform(first)
        XCTAssertEqual(loaded?.count, peaks.count)
        for (a, b) in zip(loaded ?? [], peaks) { XCTAssertEqual(a, b, accuracy: 0.002) }
        let foreign = await other.savedWaveform(first)
        let missing = await store.savedWaveform(second)
        XCTAssertNil(foreign)
        XCTAssertNil(missing)
        try Data([0]).write(to: first.file.deletingLastPathComponent().appendingPathComponent("peaks-v2"))
        let broken = await store.savedWaveform(first)
        XCTAssertNil(broken)
        let restored = await OfflineLibrary(directory: root).savedLyrics(first)
        XCTAssertEqual(restored?.first?.text, "🎵 <00:01.2>A")
        XCTAssertEqual(restored?.first?.start, 1)
        let leaked = await other.savedLyrics(first)
        let leakedArt = await other.savedCover(first)
        XCTAssertNil(leaked)
        XCTAssertNil(leakedArt)
        do { try await other.saveCover(cover, for: first); XCTFail("Wrong account") } catch DNError.invalidResponse {}
        do { try await store.saveCover(Data(count: 2097153), for: first); XCTFail("Oversize") } catch DNError.invalidResponse {}
        let shared = await store.shareCover(from: first, to: second)
        XCTAssertTrue(shared)
        try await store.removeLyrics(first)
        let cleared = await store.savedLyrics(first)
        XCTAssertNil(cleared)
        let remainingArt = await store.savedCover(first)
        XCTAssertEqual(remainingArt, cover)
        try Data([0]).write(to: first.file.deletingLastPathComponent().appendingPathComponent("lyrics.json"))
        let damaged = await store.savedLyrics(first)
        let songs = await store.scan()
        XCTAssertNil(damaged)
        XCTAssertEqual(songs.count, 2)
        try await store.remove(first)
        let linked = await store.savedCover(second)
        XCTAssertEqual(linked, cover)
        try await store.clear()
        let removed = await store.savedCover(second)
        XCTAssertNil(removed)
    }
}
