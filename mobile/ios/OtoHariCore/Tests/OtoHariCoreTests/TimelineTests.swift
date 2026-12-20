import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class TimelineTests: XCTestCase {
    func testStyleAndTimeOptionsSurviveGridAndCodeSharing() throws {
        for style in SeekStyle.allCases {
            let grid = PlayerGrid.starter(wide: true)
            let bar = TimelineOptions(seekStyle: style, showElapsed: false, showDuration: true, showRemaining: true)
            var tile = try XCTUnwrap(grid.item(.timeline))
            tile.timeline = bar
            let updated = try XCTUnwrap(grid.putting(tile))
            let code = try XCTUnwrap(PlayerLayoutCode.encode(updated))
            XCTAssertEqual(updated, PlayerLayoutCode.read(code))
            let json = String(decoding: try updated.encode(), as: UTF8.self)
            XCTAssertNil(PlayerGrid.decode(Data(json.replacingOccurrences(of: "\"showRemaining\":true", with: "\"showRemaining\":1").utf8)))
            XCTAssertNil(PlayerGrid.decode(Data(json.replacingOccurrences(of: "\"seekStyle\":\"\(style.rawValue)\"", with: "\"seekStyle\":\"other\"").utf8)))
            var title = try XCTUnwrap(grid.item(.title))
            title.timeline = bar
            XCTAssertNil(grid.putting(title))
        }
    }

    func testLabelsAreOptionalAndBounded() {
        XCTAssertEqual("1:12 / 3:20", TimelineOptions().stamp(position: 72, length: 200))
        var remaining = TimelineOptions(showElapsed: false, showDuration: false, showRemaining: true)
        XCTAssertEqual("−0:00", remaining.stamp(position: 26, length: 25))
        XCTAssertEqual("−1:00", remaining.stamp(position: 10, length: 70))
        XCTAssertEqual("–:––", remaining.stamp(position: 10, length: .nan))
        remaining.showRemaining = false
        XCTAssertEqual("", remaining.stamp(position: 0, length: 0))
    }

    func testPeaksUseBothChannelsAndAudioTimestamps() throws {
        var peaks = try XCTUnwrap(TrackPeaks(duration: 1))
        XCTAssertTrue(peaks.finish().isEmpty)
        XCTAssertTrue(peaks.add([0, .min], rate: 44100, channels: 2, offset: 0))
        XCTAssertTrue(peaks.add([-16384, 16384, 100, 100], rate: 44100, channels: 2, offset: 0.5))
        XCTAssertTrue(peaks.add([8192], rate: 48000, channels: 1, offset: 0.999999))
        XCTAssertTrue(peaks.add([32767], rate: 48000, channels: 1, offset: 1))
        let bins = peaks.finish()
        XCTAssertEqual(bins.count, 112)
        XCTAssertEqual(bins.first, 1)
        // Both stereo frames contribute to the middle bin before display shaping.
        let rms = peaks.rawRms()
        XCTAssertEqual(rms[0], sqrt(0.5), accuracy: 0.00001)
        let quiet: Float = 100.0 / 32768
        XCTAssertEqual(rms[56], sqrt((0.25 + quiet * quiet) / 2), accuracy: 0.00001)
        XCTAssertEqual(rms[111], 0.25)
        XCTAssertGreaterThan(bins[56], bins[111])
        XCTAssertEqual(bins.filter { $0 > 0 }.count, 3)
    }

    func testInvalidInputCannotPopulateGraph() throws {
        var peaks = try XCTUnwrap(TrackPeaks(duration: 1))
        XCTAssertFalse(peaks.add([1], rate: 44100, channels: 2, offset: 0))
        XCTAssertFalse(peaks.add([1], rate: 0, channels: 1, offset: 0))
        XCTAssertFalse(peaks.add([1], rate: 44100, channels: 1, offset: .infinity))
        XCTAssertNil(TrackPeaks(duration: 3601))
        XCTAssertTrue(peaks.finish().isEmpty)
    }
}
