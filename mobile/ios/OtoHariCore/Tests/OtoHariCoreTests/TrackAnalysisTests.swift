import XCTest
@testable import OtoHariCore

final class TrackAnalysisTests: XCTestCase {
    func testPreviewAndSourceMeasurements() {
        let data = TrackAnalysis(["track_gain_db": 3.5, "dr_score": 11, "lra_lu": 6,
            "true_peak_dbtp": -0.5, "effective_bit_depth": 16, "flac_md5_status": "pass",
            "waveform_peaks": Array(repeating: 255, count: 80), "waveform_rms": Array(repeating: 0, count: 80)])
        XCTAssertEqual(data.loudness.trackGain, 3.5)
        XCTAssertEqual(data.waveform, Array(repeating: 0.5, count: 80))
        let summary = data.summary(.en)
        for item in ["DR 11", "LRA 6", "-0.5 dBTP", "Effective bit depth 16", "checksum verified"] {
            XCTAssertTrue(summary.contains(item))
        }
    }

    func testOldServersAndMalformedEnvelopesKeepTheLocalFallback() {
        let legacy = TrackAnalysis(["album_gain_db": 1])
        XCTAssertTrue(legacy.waveform.isEmpty)
        XCTAssertTrue(legacy.summary(.en).isEmpty)
        XCTAssertEqual(legacy.loudness.albumGain, 1)
        let invalid: [Any] = [-1, 256, 0.5, "2", false, NSNull()]
        for bad in invalid {
            var row: Row = ["waveform_peaks": Array<Any>(repeating: 123, count: 79) + [bad],
                            "waveform_rms": Array(repeating: 100, count: 79), "flac_md5_status": "unknown",
                            "effective_bit_depth": true, "true_peak_dbtp": "bad"]
            XCTAssertTrue(TrackAnalysis(row).waveform.isEmpty)
            XCTAssertTrue(TrackAnalysis(row).summary(.en).isEmpty)
            row["waveform_rms"] = Array(repeating: 255, count: 80)
            XCTAssertEqual(TrackAnalysis(row).waveform, Array(repeating: 1, count: 80))
        }
    }
}
