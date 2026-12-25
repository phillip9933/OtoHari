import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class TrackPeaksTests: XCTestCase {
    func testChunkedRmsMatchesScalarAtOddBoundariesForEveryChannel() throws {
        let framesPerBin = 513, frameCount = framesPerBin * WaveformEnvelope.bins
        let rate = 44100.0
        for channels in [1, 2, 3, 8] {
            var prefixes = [[Float]]()
            var peaks = try XCTUnwrap(TrackPeaks(duration: Double(frameCount) / rate) { prefixes.append($0) })
            let samplesPerBin = framesPerBin * channels
            let pcm = (0..<(frameCount * channels)).map { index -> Int16 in
                let sample = Int16(truncatingIfNeeded: index * 1097 + 32768)
                return sample >> ((index / samplesPerBin) % 7)
            }
            var expected = [Float]()
            for start in stride(from: 0, to: pcm.count, by: samplesPerBin) {
                var energy = 0.0
                for sample in pcm[start..<(start + samplesPerBin)] {
                    let value = Double(sample) / 32768
                    energy += value * value
                }
                expected.append(Float(sqrt(energy / Double(samplesPerBin))))
            }
            pcm.withUnsafeBufferPointer { buffer in
                for start in stride(from: 0, to: frameCount, by: 997) {
                    let end = min(start + 997, frameCount)
                    let block = UnsafeBufferPointer(rebasing: buffer[(start * channels)..<(end * channels)])
                    XCTAssertTrue(peaks.add(block, rate: rate, channels: channels, offset: Double(start) / rate))
                }
            }
            XCTAssertEqual(peaks.rawRms(), expected)
            XCTAssertEqual(peaks.finish(), WaveformEnvelope.shape(expected))
            XCTAssertFalse(prefixes.isEmpty)
            for prefix in prefixes {
                XCTAssertEqual(prefix, expected.prefix(prefix.count).map(WaveformEnvelope.shapeProvisional))
            }
        }
    }

    func testMaximumPcmBlockAtFullScaleDoesNotOverflow() throws {
        var peaks = try XCTUnwrap(TrackPeaks(duration: 3600))
        var pcm = [Int16](repeating: .min, count: 1 << 21)
        XCTAssertTrue(peaks.add(pcm, rate: 192000, channels: 1, offset: 0))
        XCTAssertEqual(peaks.rawRms().first, 1)
        pcm.append(0)
        XCTAssertFalse(peaks.add(pcm, rate: 192000, channels: 1, offset: 0))
    }

    func testModernLoudMasterRetainsVerseAndChorusContrast() {
        let raw: [Float] = (0..<WaveformEnvelope.bins).map { i in
            switch i {
            case 0..<8: return 0.0003
            case 8..<24: return 0.09
            case 24..<56: return 0.21
            case 56..<76: return 0.30
            default: return 0.42
            }
        }
        let shaped = WaveformEnvelope.shape(raw)
        XCTAssertEqual(shaped.count, WaveformEnvelope.bins)
        XCTAssertEqual(shaped[2], 0, accuracy: 0.001)
        XCTAssertLessThan(shaped[14], 0.15)
        XCTAssertGreaterThan(shaped[40], 0.18)
        XCTAssertLessThan(shaped[40], 0.45)
        XCTAssertGreaterThan(shaped[66], shaped[40] + 0.15)
        XCTAssertGreaterThan(shaped[96], 0.95)
    }

    func testQuietClassicalAndConstantToneBehaveCleanly() {
        let classical: [Float] = (0..<WaveformEnvelope.bins).map { $0 < 56 ? 0.02 : 0.08 }
        let shapedClassical = WaveformEnvelope.shape(classical)
        XCTAssertGreaterThan(shapedClassical[90], 0.95)
        XCTAssertLessThan(shapedClassical[20], 0.25)

        let tone = [Float](repeating: 0.707, count: WaveformEnvelope.bins)
        let shapedTone = WaveformEnvelope.shape(tone)
        XCTAssertTrue(shapedTone.allSatisfy { $0 > 0.95 })
    }

    @MainActor func testOverlappingRailsShareOneScanAndLastCancellationStopsIt() async {
        let requests = WaveformRequests()
        let token = UUID()
        var scans = 0
        let joined = expectation(description: "Joined in-progress scan")
        let started = expectation(description: "First rail")
        let first = Task {
            await requests.read(token, progress: nil) { report in
                scans += 1
                report([0.2])
                started.fulfill()
                await self.fulfillment(of: [joined], timeout: 2)
                return Task.isCancelled ? [] : [0.7]
            }
        }
        await fulfillment(of: [started], timeout: 2)
        let second = await requests.read(token, progress: { prefix in
            XCTAssertEqual(prefix, [0.2])
            first.cancel()
            joined.fulfill()
        }) { _ in XCTFail("Duplicate scan"); return [] }
        let abandoned = await first.value
        XCTAssertTrue(abandoned.isEmpty)
        XCTAssertEqual(second, [0.7])
        XCTAssertEqual(scans, 1)

        let stopped = await requests.read(UUID(), progress: nil) { _ in
            requests.cancel()
            XCTAssertTrue(Task.isCancelled)
            return [0.5]
        }
        XCTAssertTrue(stopped.isEmpty)
    }

    @MainActor func testWaveformRequestsRecoversAfterEmptyResultCancellationAndTrackTransitions() async {
        let requests = WaveformRequests()
        let firstTrack = UUID()
        var attempts = 0
        // An empty first scan must clear completed work so a retry on the same occurrence runs freshly.
        let empty = await requests.read(firstTrack, progress: nil) { _ in
            attempts += 1
            return []
        }
        XCTAssertTrue(empty.isEmpty)
        let retried = await requests.read(firstTrack, progress: nil) { _ in
            attempts += 1
            return [0.4, 0.8]
        }
        XCTAssertEqual(retried, [0.4, 0.8])
        XCTAssertEqual(attempts, 2)

        // Cancelling a slow prior track on track transition must not poison subsequent forward/backward transitions.
        let slowStarted = expectation(description: "Slow track started")
        let releaseSlow = expectation(description: "Release slow track")
        let slowTask = Task {
            await requests.read(UUID(), progress: nil) { report in
                report([0.1])
                slowStarted.fulfill()
                await self.fulfillment(of: [releaseSlow], timeout: 2)
                return Task.isCancelled ? [] : [0.3]
            }
        }
        await fulfillment(of: [slowStarted], timeout: 2)

        requests.cancel()
        let nextTrack = UUID()
        let nextPeaks = await requests.read(nextTrack, progress: nil) { report in
            report([0.5])
            return [0.6, 0.9]
        }
        XCTAssertEqual(nextPeaks, [0.6, 0.9])

        // Let the cancelled prior task finish unwinding and verify another skip still succeeds cleanly.
        releaseSlow.fulfill()
        let abandoned = await slowTask.value
        XCTAssertTrue(abandoned.isEmpty)

        let previousTrack = UUID()
        let previousPeaks = await requests.read(previousTrack, progress: nil) { _ in [0.25, 0.75] }
        XCTAssertEqual(previousPeaks, [0.25, 0.75])
    }

    func testAsyncCacheWritesPrecedeLookupsAndRespectScope() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let cache = WaveformDiskCache(directory: dir, scopeKey: "one")
        let other = WaveformDiskCache(directory: dir, scopeKey: "two")
        let peaks = [Float](repeating: 1, count: WaveformEnvelope.bins)
        cache.store("track", peaks: peaks)
        let hit = await cache.lookup("track")
        let miss = await other.lookup("track")
        XCTAssertEqual(hit, peaks)
        XCTAssertNil(miss)
    }

    func testWaveformCacheFollowsAudioUnderReusedLibraryID() {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let cache = WaveformDiskCache(directory: dir, scopeKey: "scope")
        let peaks = [Float](repeating: 1, count: WaveformEnvelope.bins)
        func song(_ name: String) -> Track {
            Track(id: "a", title: name, artistName: "", albumId: "", albumTitle: "", durationSeconds: 60, format: "flac")
        }
        var track = song("Original")
        let key = track.waveformKey(duration: 60)
        cache.put(track.id, peaks: peaks)
        XCTAssertNil(cache.get(key))
        cache.put(key, peaks: peaks)
        XCTAssertEqual(cache.get(song("Renamed").waveformKey(duration: 60.025)), peaks)
        XCTAssertNil(cache.get(track.waveformKey(duration: 65)))
        track.durationSeconds = 75
        XCTAssertNil(cache.get(track.waveformKey(duration: 75)))
        XCTAssertNil(cache.get(track.waveformKey(duration: 60)))
        track.durationSeconds = nil
        XCTAssertEqual(track.waveformKey(duration: 60), key)
        XCTAssertNil(cache.get(track.waveformKey(duration: 75)))
        track.format = "mp3"
        XCTAssertNil(cache.get(track.waveformKey(duration: 60)))
        track.format = "flac"
        track.sourceAudio = SourceAudio(rate: 44100, depth: 16, bitrate: nil, channels: 2, bytes: 12345)
        let detailed = track.waveformKey(duration: 60)
        XCTAssertNotEqual(key, detailed)
        track.sourceAudio = SourceAudio(rate: 44100, depth: 16, bitrate: nil, channels: 2, bytes: 12346)
        XCTAssertNotEqual(detailed, track.waveformKey(duration: 60))
    }

    func testFullCacheTrimsOldestInBatchesAndKeepsTheNewGraph() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        let fm = FileManager.default
        defer { try? fm.removeItem(at: dir) }
        let cache = WaveformDiskCache(directory: dir, scopeKey: "listener", maxEntries: 64)
        let peaks = [Float](repeating: 1, count: WaveformEnvelope.bins)
        for i in 0..<3 { cache.put("old\(i)", peaks: peaks) }
        for name in try fm.contentsOfDirectory(atPath: dir.path) {
            try fm.setAttributes([.modificationDate: Date(timeIntervalSince1970: 1)], ofItemAtPath: dir.appendingPathComponent(name).path)
        }
        let other = dir.appendingPathComponent("unrelated")
        try Data([1]).write(to: other)
        for i in 0..<62 { cache.put("recent\(i)", peaks: peaks) }
        XCTAssertEqual(try fm.contentsOfDirectory(atPath: dir.path).count, 63)
        for i in 0..<3 { XCTAssertNil(cache.get("old\(i)")) }
        for i in 0..<62 { XCTAssertEqual(cache.get("recent\(i)"), peaks) }
        XCTAssertEqual(try Data(contentsOf: other), Data([1]))
        cache.put("recent61", peaks: peaks)
        XCTAssertEqual(cache.get("recent61"), peaks)
    }

    func testDiskCacheRoundTripsShapedWaveform() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("oh-wave-test-" + UUID().uuidString, isDirectory: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let cache = WaveformDiskCache(directory: dir, scopeKey: "https://example.test|device")
        XCTAssertNil(cache.get("track-1"))
        let peaks = (0..<WaveformEnvelope.bins).map { Float($0) / Float(WaveformEnvelope.bins - 1) }
        cache.put("track-1", peaks: peaks)
        let restored = try XCTUnwrap(cache.get("track-1"))
        XCTAssertEqual(restored.count, WaveformEnvelope.bins)
        for i in 0..<WaveformEnvelope.bins {
            XCTAssertEqual(peaks[i], restored[i], accuracy: 0.005)
        }
    }
}
