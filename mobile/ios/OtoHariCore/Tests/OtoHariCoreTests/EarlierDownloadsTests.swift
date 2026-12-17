import Foundation
import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class EarlierDownloadsClientTests: ClientFixture {
    func testEarlierDownloadsRequireLiveListenerAndAccess() async throws {
        let session = try await fixture(providers, challenge, token, #"{"id":"listener"}"#,
            #"{"allowed":true}"#, #"{"id":"listener"}"#, #"{"allowed":false}"#).link(name: "phone") { _ in }
        let owner = try await session.earlierDownloadOwner()
        XCTAssertEqual(String(decoding: owner, as: UTF8.self), "https://music.example/dn\nlistener")
        do { _ = try await session.earlierDownloadOwner(); XCTFail("Permission denied") }
        catch DNError.denied {}
        XCTAssertEqual(calls.suffix(4).map { $0.url!.path },
            ["/dn/api/v3/me", "/dn/api/v3/download/access", "/dn/api/v3/me", "/dn/api/v3/download/access"])
    }
}

final class EarlierDownloadsTests: XCTestCase {
    private let owner = String(repeating: "1", count: 64)
    private let audio = Data("fLaC".utf8) + Data(count: 65536)
    private let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    private var folder: URL { root.appendingPathComponent("DNOffline").appendingPathComponent(owner) }
    private var rows = [String: Any]()

    override func tearDownWithError() throws {
        if FileManager.default.fileExists(atPath: root.path) { try FileManager.default.removeItem(at: root) }
    }

    @discardableResult private func fixture(_ id: String, _ origin: String = "downloaded") throws -> URL {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let file = folder.appendingPathComponent(UUID().uuidString + ".flac")
        try audio.write(to: file)
        let track: [String: Any] = ["id": id, "title": "Example", "album": "One", "artist": "Band",
            "albumId": "album", "duration": 224.5, "replayGainTrackDb": -4.2, "discNumber": 2,
            "trackNumber": 7, "format": "FLAC", "streamUrl": "https://old.example/unused"]
        rows[id] = ["track": track, "origin": origin, "name": file.lastPathComponent, "bytes": audio.count]
        try JSONSerialization.data(withJSONObject: ["rows": rows]).write(to: folder.appendingPathComponent("library.json"))
        return file
    }

    func testImportReadsOnlyBoundedRegularSidecars() async throws {
        let first = try fixture("a")
        let second = try fixture("b")
        let png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
        try Data(("data:image/png;base64," + png).utf8).write(to: first.appendingPathExtension("artwork"))
        let lyrics = Data(#"{"is_synced":true,"lines":[{"text":"Hello","start_seconds":1.25}]}"#.utf8)
        try lyrics.write(to: first.appendingPathExtension("lyrics"))
        try JSONEncoder().encode(Array(repeating: 0.5, count: 112)).write(to: first.appendingPathExtension("peaks"))
        try FileManager.default.createSymbolicLink(at: second.appendingPathExtension("lyrics"),
                                                  withDestinationURL: first.appendingPathExtension("lyrics"))
        try Data("[1.5]".utf8).write(to: second.appendingPathExtension("peaks"))
        try Data(count: 1048641).write(to: second.appendingPathExtension("artwork"))
        let disk = OfflineLibrary(directory: root.appendingPathComponent("new"))
        let plan = try await disk.inspectEarlier(owner: owner, excluded: [])
        try await disk.importEarlier(plan) { _, _ in }
        let songs = await disk.scan()
        let good = try XCTUnwrap(songs.first { $0.track.id == "a" })
        let bad = try XCTUnwrap(songs.first { $0.track.id == "b" })
        let text = await disk.savedLyrics(good)
        let peaks = await disk.savedWaveform(good)
        let art = await disk.savedCover(good)
        XCTAssertEqual(text?.first?.text, "Hello")
        XCTAssertEqual(text?.first?.start, 1.25)
        XCTAssertEqual(peaks?.count, 112)
        XCTAssertEqual(art, Data(base64Encoded: png))
        let unexpectedLyrics = await disk.savedLyrics(bad)
        let unexpectedPeaks = await disk.savedWaveform(bad)
        let unexpectedCover = await disk.savedCover(bad)
        XCTAssertNil(unexpectedLyrics)
        XCTAssertNil(unexpectedPeaks)
        XCTAssertNil(unexpectedCover)
        XCTAssertEqual(try Data(contentsOf: first.appendingPathExtension("lyrics")), lyrics)
    }

    func testUnfinishedRequestsArePausedAndMergedOnlyOnConfirmation() async throws {
        try fixture("downloaded")
        let disk = OfflineLibrary(directory: root.appendingPathComponent("new"))
        let first = Track(id: "existing", title: "Song", artistName: "", albumId: "", albumTitle: "")
        _ = try await disk.manualQueue(completed: [], adding: [first])
        func write(_ keys: [String]) throws {
            let jobs = keys.map { ["track": ["id": $0, "title": $0, "streamUrl": "https://old.example/private"]] }
            let index: [String: Any] = ["rows": rows, "manual": ["jobs": jobs]]
            try JSONSerialization.data(withJSONObject: index).write(to: folder.appendingPathComponent("library.json"))
        }
        try write(["downloaded", "existing", "excluded", "a", "a", "b"])
        let plan = try await disk.inspectEarlier(owner: owner, excluded: ["excluded"], queued: ["existing"])
        XCTAssertEqual(plan.pending, 2)
        XCTAssertFalse(plan.queueUnavailable)
        try await disk.importEarlier(plan) { _, _ in }
        let untouched = try await disk.manualQueue(completed: [])
        XCTAssertEqual(untouched.map(\.id), ["existing"])
        let pendingOnly = try await disk.inspectEarlier(owner: owner, excluded: ["excluded", "downloaded"], queued: ["existing"])
        XCTAssertEqual(pendingOnly.count, 0)
        try await disk.importEarlier(pendingOnly, includePending: true) { _, _ in XCTFail() }
        let updated = try await disk.manualQueue(completed: [])
        XCTAssertEqual(updated.map(\.id), ["existing", "a", "b"])
        XCTAssertFalse(String(decoding: try JSONEncoder().encode(updated), as: UTF8.self).contains("old.example"))
        try write(["later"])
        let changed = try await disk.inspectEarlier(owner: owner, excluded: ["excluded"], queued: ["existing"])
        XCTAssertNotEqual(plan, changed)
    }

    func testUnreadableQueueKeepsAudioImportAvailable() async throws {
        try fixture("a")
        try JSONSerialization.data(withJSONObject: ["rows": rows, "manual": ["jobs": "unsupported"]] as [String: Any])
            .write(to: folder.appendingPathComponent("library.json"))
        let disk = OfflineLibrary(directory: root.appendingPathComponent("new"))
        let plan = try await disk.inspectEarlier(owner: owner, excluded: [])
        XCTAssertTrue(plan.queueUnavailable)
        XCTAssertEqual(plan.pending, 0)
        XCTAssertEqual(plan.count, 1)
    }

    func testEarlierCopiesStayIntactAndRetrySkipsExisting() async throws {
        let disk = OfflineLibrary(directory: root.appendingPathComponent("new"))
        let first = try fixture("a")
        try fixture("b", "automatic")
        try fixture("c", "cached")
        try fixture("removed")
        let plan = try await disk.inspectEarlier(owner: owner, excluded: ["removed"])
        XCTAssertEqual(plan.count, 2)
        XCTAssertEqual(plan.automatic, 1)
        XCTAssertEqual(plan.bytes, 2 * Int64(audio.count))
        XCTAssertEqual(plan.skipped, 0)
        let changed = try await disk.inspectEarlier(owner: owner, excluded: [])
        XCTAssertNotEqual(changed, plan)
        try await disk.importEarlier(plan) { _, _ in }
        let saved = await disk.scan()
        XCTAssertEqual(Set(saved.map(\.track.id)), ["a", "b"])
        let track = try XCTUnwrap(saved.first?.track)
        XCTAssertEqual(track.trackNumber, 7)
        XCTAssertEqual(track.loudness.trackGain, -4.2)
        XCTAssertEqual(track.durationSeconds, 224.5)
        XCTAssertEqual(track.format, "flac")
        XCTAssertFalse(saved.contains(where: \.automatic))
        XCTAssertEqual(try Data(contentsOf: first), audio)
        let retry = try await disk.inspectEarlier(owner: owner, excluded: ["a", "b", "removed"])
        XCTAssertEqual(retry.count, 0)
        let other = try await disk.inspectEarlier(owner: String(repeating: "2", count: 64), excluded: [])
        XCTAssertEqual(other.count, 0)
    }

    func testCancellationLeavesOnlyCompleteFilesAndRetryContinues() async throws {
        let destination = root.appendingPathComponent("new")
        let disk = OfflineLibrary(directory: destination)
        let first = try fixture("a")
        let second = try fixture("b")
        let plan = try await disk.inspectEarlier(owner: owner, excluded: [])
        let task = Task {
            try await disk.importEarlier(plan) { song, _ in
                if song.id == "b" { withUnsafeCurrentTask { $0?.cancel() } }
            }
        }
        do { try await task.value; XCTFail("Cancelled import continued") } catch is CancellationError {}
        let partial = await disk.scan()
        XCTAssertEqual(partial.map { $0.track.id }, ["a"])
        let contents = try FileManager.default.contentsOfDirectory(atPath: destination.path)
        XCTAssertFalse(contents.contains { $0.hasPrefix(".saving-") })
        let retry = try await disk.inspectEarlier(owner: owner, excluded: Set(partial.map { $0.track.id }))
        XCTAssertEqual(retry.count, 1)
        try await disk.importEarlier(retry) { _, _ in }
        let complete = await disk.scan()
        XCTAssertEqual(complete.count, 2)
        XCTAssertEqual(try Data(contentsOf: first), audio)
        XCTAssertEqual(try Data(contentsOf: second), audio)
    }

    func testInvalidOrSwappedFilesCannotBeImported() async throws {
        let disk = OfflineLibrary(directory: root.appendingPathComponent("new"))
        let file = try fixture("a")
        let plan = try await disk.inspectEarlier(owner: owner, excluded: [])
        try Data(count: audio.count).write(to: fixture("b"))
        try Data(count: 1).write(to: fixture("c"))
        let foreign = root.appendingPathComponent("other")
        try audio.write(to: foreign)
        try FileManager.default.removeItem(at: file)
        try FileManager.default.createSymbolicLink(at: file, withDestinationURL: foreign)
        let updated = try await disk.inspectEarlier(owner: owner, excluded: [])
        XCTAssertEqual(updated.skipped, 3)
        do { try await disk.importEarlier(plan) { _, _ in }; XCTFail("Source changed") } catch DNError.invalidResponse {}
        let saved = await disk.scan()
        XCTAssertTrue(saved.isEmpty)
        XCTAssertEqual(try Data(contentsOf: foreign), audio)
    }
}
