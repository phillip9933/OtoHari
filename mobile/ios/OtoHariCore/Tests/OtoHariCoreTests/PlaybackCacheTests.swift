import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

private let sample = Data("fLaC".utf8) + Data(repeating: 1, count: 1024)
private func song(_ id: String) -> Track {
    Track(id: id, title: id, artistName: "Artist", albumId: "a", albumTitle: "Disc")
}
private func audio() throws -> CapturedAudio {
    let file = try CapturedAudio(bytes: Int64(sample.count))
    try sample.write(to: file.url)
    return file
}

final class PlaybackCacheTests: XCTestCase {
    private let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    override func tearDown() {
        try? FileManager.default.removeItem(at: folder)
        super.tearDown()
    }

    func testPurgedStagingDirectoryIsRecreatedWithoutDiscardingCurrentFiles() throws {
        let staging = AudioStorage.Staging(folder)
        let files = FileManager.default
        let first = try staging.ready()
        try files.removeItem(at: first)
        let next = try staging.ready().appendingPathComponent("after-suspension")
        try sample.write(to: next, options: AudioStorage.write)
        XCTAssertEqual(try staging.ready(), first)
        XCTAssertEqual(try Data(contentsOf: next), sample)
    }

    #if os(iOS)
    func testAudioStorageRequestsLockScreenProtection() {
        XCTAssertTrue(AudioStorage.write.contains(.completeFileProtectionUntilFirstUserAuthentication))
        for directory in [false, true] {
            XCTAssertEqual(AudioStorage.attributes(directory: directory)[.protectionKey] as? FileProtectionType,
                           .completeUntilFirstUserAuthentication)
        }
    }

    func testStagedAndSavedTracksKeepLockScreenProtection() async throws {
        #if targetEnvironment(simulator)
        // Check a control file independent of the code under test. Simulator
        // volumes may accept protection options but expose no protection class.
        let control = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: control) }
        try sample.write(to: control, options: .completeFileProtectionUntilFirstUserAuthentication)
        let attributes = try FileManager.default.attributesOfItem(atPath: control.path)
        try XCTSkipIf(attributes[.protectionKey] == nil, "Simulator does not expose file protection. Verify on device.")
        #endif
        let audio = try CapturedAudio(bytes: Int64(sample.count))
        let file = try FileHandle(forWritingTo: audio.url)
        try file.write(contentsOf: sample)
        try file.close()
        func verify(_ url: URL) throws {
            let values = try FileManager.default.attributesOfItem(atPath: url.path)
            XCTAssertEqual(values[.protectionKey] as? FileProtectionType, .completeUntilFirstUserAuthentication)
        }
        try verify(audio.url)
        let saved = try await OfflineLibrary(directory: folder).store(song("one"), from: audio.url, expected: audio.bytes)
        try verify(saved.file)
        try verify(saved.file.deletingLastPathComponent().appendingPathComponent("track.json"))
    }
    #endif

    func testExistingPoliciesStayOptedOutWithIndependentLimits() throws {
        var policy = try JSONDecoder().decode(DownloadPolicy.self, from: Data(#"{"sources":[],"unmetered":true,"limitMiB":128}"#.utf8))
        XCTAssertFalse(policy.cachePlayback)
        XCTAssertEqual(policy.cacheBytes, 512 * 1048576)
        policy.cachePlayback = true
        policy.cacheMiB = 2048
        XCTAssertEqual(policy.bytes, 128 * 1048576)
        XCTAssertEqual(try JSONDecoder().decode(DownloadPolicy.self, from: JSONEncoder().encode(policy)), policy)
        policy.cacheMiB = Int.max
        XCTAssertFalse(policy.valid)
        XCTAssertEqual(policy.cacheBytes, 0)
    }

    func testRangesRequireTrustworthyVersion() throws {
        let range = try XCTUnwrap(StreamRange(status: 206, header: "bytes 3-5/6", offset: 3, length: 3, coding: nil))
        let changed = "Sun, 13 Dec 2026 00:00:00 GMT"
        let sent = "Sun, 13 Dec 2026 00:01:00 GMT"
        XCTAssertEqual(range.cacheIdentity(tag: "\"abc\"", modified: nil, date: nil, request: 1), "etag:\"abc\"")
        XCTAssertNil(range.cacheIdentity(tag: "W/\"abc\"", modified: changed, date: sent, request: 2))
        XCTAssertNil(range.cacheIdentity(tag: nil, modified: changed, date: changed, request: 3))
        XCTAssertEqual(range.cacheIdentity(tag: nil, modified: changed, date: sent, request: 4), "modified:" + changed)
        XCTAssertNil(StreamRange(status: 200, header: "bytes 0-2/6", offset: 0, length: 3, coding: nil))
        let whole = try XCTUnwrap(StreamRange(status: 200, header: nil, offset: 0, length: 6, coding: nil))
        XCTAssertEqual(whole.cacheIdentity(tag: nil, modified: nil, date: nil, request: 5), "request:5")
    }

    func testSeekOverlapsAndChangedVersionCanOnlyFinishOnce() async {
        let done = expectation(description: "complete")
        done.assertForOverFulfill = true
        let capture = PlaybackCapture(budget: 8) { file in
            XCTAssertEqual(try? Data(contentsOf: file.url), Data("abcdefgh".utf8))
            done.fulfill()
        }
        capture.activate()
        capture.receive(Data("XXXX".utf8), at: 0, total: 8, identity: "old")
        capture.receive(Data("efgh".utf8), at: 4, total: 8, identity: "new")
        capture.receive(Data("ab".utf8), at: 0, total: 8, identity: "new")
        capture.receive(Data("bcdef".utf8), at: 1, total: 8, identity: "new")
        capture.receive(Data("XXXXXXXX".utf8), at: 0, total: 8, identity: "new")
        await fulfillment(of: [done], timeout: 3)
    }

    func testIncompleteOversizedAndNeverPlayedAreDiscarded() async {
        let unexpected = expectation(description: "no cache")
        unexpected.isInverted = true
        let capture = PlaybackCapture(budget: 4) { _ in unexpected.fulfill() }
        capture.activate()
        capture.receive(Data("abcde".utf8), at: 0, total: 5, identity: "a")
        capture.receive(Data("def".utf8), at: 2, total: 4, identity: "a")
        capture.receive(Data("abc".utf8), at: 0, total: 4, identity: "b")
        capture.close()
        capture.receive(Data("d".utf8), at: 3, total: 4, identity: "b")
        let skipped = PlaybackCapture(budget: 4) { _ in unexpected.fulfill() }
        skipped.receive(Data("abcd".utf8), at: 0, total: 4, identity: "c")
        skipped.close()
        skipped.activate()
        await fulfillment(of: [unexpected], timeout: 0.2)
    }

    func testConvertedFileOutlivesDecoderWithoutSecondDownload() async throws {
        let original = try audio()
        let done = expectation(description: "promoted")
        let capture = PlaybackCapture(budget: original.bytes) { file in
            XCTAssertEqual(try? Data(contentsOf: file.url), sample)
            done.fulfill()
        }
        capture.staged(original.url, bytes: original.bytes)
        XCTAssertEqual(try Data(contentsOf: original.url), sample)
        try FileManager.default.removeItem(at: original.url)
        capture.activate()
        await fulfillment(of: [done], timeout: 3)
    }

    func testPromotionDoesNotRedownloadOrEvictManualAndAutomaticFiles() async throws {
        let disk = OfflineLibrary(directory: folder)
        var index = DownloadIndex()
        index.policy.cachePlayback = true
        try await disk.saveIndex(index)
        for key in ["a", "b", "c"] {
            _ = try await disk.installCache(audio(), track: song(key), protected: [])
        }
        let saved = await disk.scan()
        XCTAssertEqual(saved.filter(\.cached).count, 3)
        let plan = DownloadPlan(index: index, wanted: [song("b")], incomplete: false)
        let batch = DownloadBatch(plan, saved: saved, queued: ["b"])
        XCTAssertEqual(batch.promotions.map(\.track.id), ["b"])
        XCTAssertTrue(batch.missing.isEmpty)
        XCTAssertEqual(batch.remaining, index.policy.bytes - Int64(sample.count))
        try await disk.promoteCache(XCTUnwrap(batch.promotions.first))
        try await disk.makeManual(XCTUnwrap(saved.first))
        try await disk.trimCache(limit: 0)
        let retained = await OfflineLibrary(directory: folder).scan()
        XCTAssertEqual(retained.map(\.track.id), ["a", "b"])
        XCTAssertEqual(retained.map(\.automatic), [false, true])
        XCTAssertFalse(retained.contains(where: \.cached))
        let duplicate = try await disk.installCache(audio(), track: song("a"), protected: [])
        XCTAssertNil(duplicate)
    }

    func testEvictionHonorsRecentPlaybackAndProtectedTracks() async throws {
        let disk = OfflineLibrary(directory: folder)
        var index = DownloadIndex()
        index.policy.cachePlayback = true
        try await disk.saveIndex(index)
        for id in ["a", "b", "c"] {
            _ = try await disk.installCache(audio(), track: song(id), protected: [])
        }
        let saved = await disk.scan()
        for row in saved {
            let marker = row.file.deletingLastPathComponent().appendingPathComponent("cached")
            try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSince1970: 1)], ofItemAtPath: marker.path)
        }
        try await disk.touchCache(XCTUnwrap(saved.first))
        try await disk.trimCache(limit: 2 * Int64(sample.count), protected: ["b"])
        let left = await disk.scan()
        XCTAssertEqual(left.map(\.track.id), ["a", "b"])
        let cleared = try await disk.trimCache(limit: 0, protected: ["b"])
        XCTAssertFalse(cleared)
        let protected = await disk.scan()
        XCTAssertEqual(protected.map(\.track.id), ["b"])
        let finished = try await disk.trimCache(limit: 0)
        XCTAssertTrue(finished)
    }

    func testPolicyRecheckedAtInstallAndInvalidAudioRejected() async throws {
        let disk = OfflineLibrary(directory: folder)
        var index = DownloadIndex()
        try await disk.saveIndex(index)
        let disabled = try await disk.installCache(audio(), track: song("a"), protected: [])
        XCTAssertNil(disabled)
        index.policy.cachePlayback = true
        index.excluded.insert("a")
        try await disk.saveIndex(index)
        let excluded = try await disk.installCache(audio(), track: song("a"), protected: [])
        XCTAssertNil(excluded)
        let corrupt = try audio()
        try Data(repeating: 1, count: sample.count).write(to: corrupt.url)
        do {
            _ = try await disk.installCache(corrupt, track: song("b"), protected: [])
            XCTFail("Invalid audio accepted")
        } catch DNError.invalidResponse {}
        let left = await disk.scan()
        XCTAssertTrue(left.isEmpty)
    }
}

final class PlaybackCacheClientTests: ClientFixture {
    @MainActor func testPlaybackCacheUsesOnlyDownloadAccessAndStoresReceivedBytes() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let disk = OfflineLibrary(directory: folder)
        let session = DroppedNeedle.LibrarySession(client: try fixture(#"{"allowed":true}"#), token: "test", device: "Phone")
        let writer = PlaybackCacheWriter(disk: disk, session: session)
        var index = DownloadIndex()
        XCTAssertNil(writer.capture(song("a"), policy: index.policy, allowed: { true }, protected: { [] }, update: { _ in XCTFail() }))
        index.policy.cachePlayback = true
        try await disk.saveIndex(index)
        XCTAssertNil(writer.capture(song("a"), policy: index.policy, allowed: { false }, protected: { [] }, update: { _ in XCTFail() }))
        let done = expectation(description: "cache updated")
        let capture = try XCTUnwrap(writer.capture(song("a"), policy: index.policy, allowed: { true }, protected: { [] }) { rows in
            XCTAssertEqual(rows.first?.cached, true)
            XCTAssertEqual(rows.first.flatMap { try? Data(contentsOf: $0.file) }, sample)
            done.fulfill()
        })
        capture.activate()
        capture.receive(sample, at: 0, total: Int64(sample.count), identity: "test")
        await fulfillment(of: [done], timeout: 3)
        await writer.settle()
        XCTAssertEqual(calls.compactMap { $0.url?.path }, ["/dn/api/v3/download/access"])
    }

    @MainActor func testInvalidatedAndDeniedCapturesCannotSave() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let disk = OfflineLibrary(directory: folder)
        var index = DownloadIndex()
        index.policy.cachePlayback = true
        try await disk.saveIndex(index)
        let session = DroppedNeedle.LibrarySession(client: try fixture(#"{"allowed":false}"#), token: "test", device: "Phone")
        let writer = PlaybackCacheWriter(disk: disk, session: session)
        let unexpected = expectation(description: "no update")
        unexpected.isInverted = true
        for reset in [true, false] {
            let capture = try XCTUnwrap(writer.capture(song("a"), policy: index.policy, allowed: { true }, protected: { [] }) { _ in unexpected.fulfill() })
            capture.receive(sample, at: 0, total: Int64(sample.count), identity: "test")
            if reset { writer.invalidate() }
            capture.activate()
        }
        await fulfillment(of: [unexpected], timeout: 0.3)
        await writer.settle()
        XCTAssertEqual(calls.count, 1)
        let saved = await disk.scan()
        XCTAssertTrue(saved.isEmpty)
    }
}
