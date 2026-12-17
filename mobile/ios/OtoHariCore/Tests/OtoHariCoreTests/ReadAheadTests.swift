import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

private func song(_ id: String) -> Track {
    Track(id: id, title: id, artistName: "Artist", albumId: "a", albumTitle: "Disc")
}

private func audio() throws -> CapturedAudio {
    let sample = Data("fLaC".utf8) + Data(repeating: 1, count: 1024)
    let file = try CapturedAudio(bytes: Int64(sample.count))
    try sample.write(to: file.url)
    return file
}

final class ReadAheadTests: XCTestCase {
    func testIndependentLimitsAndEarlierSettings() throws {
        var policy = try JSONDecoder().decode(DownloadPolicy.self, from: Data(#"{"sources":[],"unmetered":true,"limitMiB":128}"#.utf8))
        XCTAssertFalse(policy.readsAhead)
        policy.aheadWifi.count = 5
        policy.aheadCellular.count = 1
        policy.aheadCellular.rateKiBps = 64
        XCTAssertTrue(policy.valid)
        XCTAssertFalse(policy.cachePlayback)
        XCTAssertEqual(try JSONDecoder().decode(DownloadPolicy.self, from: JSONEncoder().encode(policy)), policy)
        XCTAssertEqual(policy.aheadWifi.delay(bytes: 65536, elapsed: 0), 0)
        XCTAssertEqual(policy.aheadCellular.delay(bytes: 65536, elapsed: 0.25), 0.75)
        XCTAssertEqual(policy.aheadCellular.delay(bytes: 65536, elapsed: 2), 0)
        policy.aheadWifi.count = Int.max
        XCTAssertFalse(policy.valid)
    }

    func testQueueOrderWrapDuplicatesAndSleep() {
        let queue = ["b", "a", "b", "d", "c"].map(song)
        var settings = ReadAhead()
        settings.count = 3
        func upcoming(_ position: Int, _ mode: Int, _ sleep: Int = 0) -> [String] {
            settings.upcoming(queue, index: position, repeatMode: mode, sleepTracks: sleep).map(\.id)
        }
        XCTAssertEqual(upcoming(0, 0), ["a", "d"])
        XCTAssertEqual(upcoming(3, 0), ["c"])
        XCTAssertEqual(upcoming(3, 2), ["c", "b", "a"])
        XCTAssertEqual(upcoming(3, 2, 2), ["c"])
        XCTAssertTrue(upcoming(2, 0, 1).isEmpty)
        XCTAssertTrue(upcoming(2, 1).isEmpty)
        XCTAssertTrue(upcoming(-1, 2).isEmpty)
    }

    @MainActor func testOneWindowSkipsLocalSongsProtectsNearerAndHonorsClear() async {
        let reader = QueueReadAhead()
        var settings = ReadAhead()
        settings.count = 3
        let profile = AheadProfile(cellular: false, quality: StreamQuality(), settings: settings)
        var saved = [String]()
        func follow(_ index: Int) {
            reader.follow(["a", "b", "c", "d"].map(song), index: index, repeatMode: 0, sleepTracks: 0,
                          profile: profile, room: { track, _ in track.id == "b" ? nil : 4096 },
                          fetch: { _, _ in try audio() }, save: { track, _, keep in
                XCTAssertTrue(keep.contains("b"))
                if track.id == "d" { XCTAssertTrue(keep.contains("c")) }
                saved.append(track.id)
            })
        }
        follow(0)
        await reader.settle()
        follow(0)
        await reader.settle()
        reader.clear()
        follow(0)
        await reader.settle()
        XCTAssertEqual(saved, ["c", "d"])
        follow(1)
        await reader.settle()
        XCTAssertEqual(saved, ["c", "d", "c", "d"])
    }

    @MainActor func testRetiredWindowDiscardsLateCompletion() async {
        let reader = QueueReadAhead()
        var settings = ReadAhead()
        settings.count = 1
        let profile = AheadProfile(cellular: true, quality: StreamQuality(), settings: settings)
        let started = expectation(description: "Request started")
        let finished = expectation(description: "Retired request returned")
        reader.follow(["a", "b"].map(song), index: 0, repeatMode: 0, sleepTracks: 0, profile: profile,
                      room: { _, _ in 4096 }, fetch: { _, _ in
            started.fulfill()
            try? await Task.sleep(nanoseconds: 5_000_000_000)
            defer { finished.fulfill() }
            return try audio()
        }, save: { _, _, _ in XCTFail("Saved a retired response") })
        await fulfillment(of: [started], timeout: 2)
        reader.stop()
        await fulfillment(of: [finished], timeout: 2)
    }

    func testInstallChecksCurrentNetworkSettingsAgain() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let disk = OfflineLibrary(directory: folder)
        var index = DownloadIndex()
        index.policy.aheadWifi.count = 1
        let wifi = AheadProfile(cellular: false, quality: StreamQuality(), settings: index.policy.aheadWifi)
        let mobile = AheadProfile(cellular: true, quality: StreamQuality(), settings: index.policy.aheadWifi)
        try await disk.saveIndex(index)
        let denied = try await disk.installCache(audio(), track: song("b"), protected: [], ahead: mobile)
        XCTAssertNil(denied)
        let saved = try await disk.installCache(audio(), track: song("b"), protected: [], ahead: wifi)
        XCTAssertEqual(saved?.first?.track.id, "b")
        try await disk.saveIndex(DownloadIndex())
        let stale = try await disk.installCache(audio(), track: song("c"), protected: [], ahead: wifi)
        XCTAssertNil(stale)
    }
}
