import XCTest
import OtoHariCore
@testable import OtoHariPlayback

final class LocalLoudnessTests: XCTestCase {
    private func sample(start: Int = 0) throws -> LocalLoudness.Measurement {
        let meter = try XCTUnwrap(LocalLoudness.Recording(duration: 48_000, timescale: 48_000, rate: 48_000, channels: 2))
        for offset in stride(from: 0, to: 48_000, by: 1_000) {
            var packet: [Int16] = []
            for frame in offset..<(offset + 1_000) {
                let value = Int16(8192 * sin(Double(frame) * .pi / 24))
                packet.append(value)
                packet.append(-value)
            }
            packet.withUnsafeBufferPointer {
                meter.add($0, rate: 48_000, channels: 2, timestamp: Int64(start + offset), timescale: 48_000, frames: 1_000)
            }
        }
        return try XCTUnwrap(meter.finish(complete: true))
    }

    func testAntiphaseStereoAtNativeRate() throws {
        let result = try sample()
        XCTAssertEqual(result.samplePeak, 0.25, accuracy: 0.0001)
        XCTAssertEqual(result.lufs, -12.04, accuracy: 0.1)
    }

    func testRequiresExactTimestampsCompleteDecodeAndContinuousCoverage() throws {
        XCTAssertNil(LocalLoudness.Recording(duration: 600, timescale: 600, rate: 48_000, channels: 1))
        XCTAssertNil(LocalLoudness.Recording(duration: 48_000, timescale: 48_000, rate: 48_000, channels: 6))
        let packet = (0..<12_000).map { Int16($0 % 2 == 0 ? -10_000 : 10_000) }
        for (stamp, scale, complete) in [(0, 48_000, true), (12_001, 48_000, true), (12_000, 600, true), (12_000, 48_000, false)] {
            let meter = try XCTUnwrap(LocalLoudness.Recording(duration: 24_000, timescale: 48_000, rate: 48_000, channels: 1))
            packet.withUnsafeBufferPointer {
                meter.add($0, rate: 48_000, channels: 1, timestamp: 0, timescale: 48_000, frames: 12_000)
                meter.add($0, rate: 48_000, channels: 1, timestamp: Int64(stamp), timescale: Int32(scale), frames: 12_000)
            }
            XCTAssertNil(meter.finish(complete: complete))
        }
    }

    @MainActor func testPerRevisionCacheIgnoresRemoteAmbiguousAndLateResults() async throws {
        let cache = LocalLoudness.Cache()
        let uuid = UUID().uuidString
        let file = URL(fileURLWithPath: "/saved/song-\(uuid)/audio.flac")
        let tags = Loudness()
        let measurement = try sample()
        XCTAssertNil(LocalLoudness.revision(of: URL(string: "https://test.invalid/song-\(uuid)/audio.flac")!))
        XCTAssertNil(LocalLoudness.revision(of: file.deletingLastPathComponent().appendingPathComponent("audio.mp3")))
        XCTAssertNil(LocalLoudness.revision(of: URL(fileURLWithPath: "/temporary/audio.flac")))
        XCTAssertNil(cache.capture(file, track: "42", tags: tags, enabled: false, mode: .track))
        XCTAssertNil(cache.capture(file, track: "42", tags: tags, enabled: true, mode: .album))
        XCTAssertNil(cache.capture(file, track: "42", tags: Loudness(albumGain: 0), enabled: true, mode: .track))
        let capture = try XCTUnwrap(cache.capture(file, track: "42", tags: tags, enabled: true, mode: .track))
        capture.finish(measurement)
        XCTAssertEqual(cache.get(track: "42", version: uuid), measurement)
        XCTAssertNil(cache.get(track: "42", version: UUID().uuidString))
        XCTAssertNil(cache.get(track: "24", version: uuid))
        XCTAssertNil(cache.capture(file, track: "42", tags: tags, enabled: true, mode: .track))
        cache.clear()
        capture.finish(measurement)
        XCTAssertNil(cache.get(track: "42", version: uuid))
    }

    func testTagPrecedencePeakCeilingAndExactRetryScale() throws {
        let result = try sample()
        let options = SoundSettings(gain: .track, replayGainPreampDB: 12, untaggedPreampDB: -6)
        for tags in [Loudness(albumGain: 0), Loudness(trackGain: -4)] {
            XCTAssertEqual(LocalLoudness.factor(enabled: true, settings: options, tags: tags, local: result),
                           options.gainFactor(for: tags))
        }
        let tags = Loudness(trackPeak: 1)
        let factor = LocalLoudness.factor(enabled: true, settings: options, tags: tags, local: result)
        XCTAssertEqual(factor, pow(10, -1.0 / 20), accuracy: 1e-8)
        XCTAssertEqual(LocalLoudness.factor(enabled: false, settings: options, tags: tags, local: result),
                       options.gainFactor(for: tags))
        var gain = PlaybackGain()
        gain.prepare(.track, tags: tags)
        gain.started()
        var retry = try XCTUnwrap(gain.forRetry(inferredScale: factor))
        XCTAssertEqual(retry.inferredForRetry, factor)
        retry.select(.album)
        XCTAssertNil(retry.inferredForRetry)
    }
}
