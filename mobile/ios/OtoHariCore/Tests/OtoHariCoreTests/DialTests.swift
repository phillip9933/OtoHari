import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class DialTests: XCTestCase {
    func testRelativeTurnsWrapClampAndReanchorAtCentre() {
        var dial = Dial(0.8)
        dial.turn(x: 0, y: -10)
        XCTAssertEqual(dial.value, 0.8)
        dial.turn(x: 10, y: 0)
        XCTAssertEqual(dial.value, 1)
        dial.turn(x: 0, y: -10)
        XCTAssertEqual(dial.value, 2.0/3, accuracy: 0.0001)
        dial.turn(x: 0, y: 0)
        dial.turn(x: 1, y: 10)
        let before = dial.value
        XCTAssertEqual(before, 2.0/3, accuracy: 0.0001)
        dial.turn(x: -1, y: 10)
        XCTAssertEqual(dial.value, before + 0.04, accuracy: 0.01)
    }

    func testDialsFitShareCodeAndRejectMalformedControls() throws {
        for wide in [false, true] {
            let grid = PlayerGrid.dials(wide: wide)
            XCTAssertEqual(grid, PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(grid))))
            var volume = try XCTUnwrap(grid.item(.volume))
            XCTAssertEqual(volume.knobStyle, "listening-room")
            volume.knobSize = 513
            XCTAssertNil(grid.putting(volume))
            let text = String(decoding: try grid.encode(), as: UTF8.self)
            XCTAssertNil(PlayerLayoutCode.read(text.replacingOccurrences(of: "listening-room", with: "invalid")))
            XCTAssertNil(PlayerLayoutCode.read(text.replacingOccurrences(of: "player-volume", with: "player-album")))
            var seek = try XCTUnwrap(grid.item(.seek))
            seek.timeline = TimelineOptions(seekStyle: .waveform)
            XCTAssertFalse(try XCTUnwrap(grid.putting(seek)).usesWaveform)
            seek.rotary = false
            let slider = try XCTUnwrap(grid.putting(seek))
            XCTAssertTrue(slider.usesWaveform)
            XCTAssertEqual(slider, PlayerGrid.decode(try slider.encode()))
        }
    }

    func testVolumeChangesKeepFadeRatioAndSurviveHandoff() throws {
        var level = PlayerLevel()
        let edge = SmartFade.Edge(levels: Array(repeating: 0, count: 20) + [0.2], peaks: Array(repeating: 1, count: 21), duration: 90)
        var plan = try XCTUnwrap(SmartFade(tail: edge, head: edge, maximum: 2000))
        level.mix = plan.blend(elapsed: 0, headElapsed: 0, uptimeMs: 0, available: true, playing: true, outgoingGain: 1, incomingGain: 1)
        level.adjust(40)
        XCTAssertEqual(level.head, 0)
        XCTAssertEqual(level.tail, 0.4)
        level.mix = plan.blend(elapsed: 10, headElapsed: 10, uptimeMs: 10, available: true, playing: true, outgoingGain: 1, incomingGain: 1)
        XCTAssertEqual(level.head, 0.28284, accuracy: 0.001)
        XCTAssertEqual(level.head * level.head + level.tail * level.tail, 0.16, accuracy: 0.001)
        level.adjust(100)
        XCTAssertEqual(level.head + level.tail, 1, accuracy: 0.001)
        level.adjust(0)
        XCTAssertEqual(level.tail + level.head, 0)
        level.adjust(70)
        level.adjust(101)
        XCTAssertEqual(level.tail, 0.49497, accuracy: 0.001)
        XCTAssertEqual(level.head, 0.49497, accuracy: 0.001)
        level.mix = .incoming
        XCTAssertEqual(level.head, 0.7)
        XCTAssertEqual(level.tail, 0)
    }
}
