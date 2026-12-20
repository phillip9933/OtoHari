import XCTest
@testable import OtoHariPlayback

final class TrackPeaksTests: XCTestCase {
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
