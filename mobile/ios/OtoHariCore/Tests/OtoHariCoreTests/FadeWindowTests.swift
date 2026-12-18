import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class FadeWindowTests: XCTestCase {
    func testOffOverrideIsDifferentFromRemovingIt() {
        var profile = FadeProfile()
        profile.set(TrackFades(500, 2000), for: nil)
        profile.set(TrackFades(), for: "gapless")
        profile.set(TrackFades(4000, 100), for: nil)
        XCTAssertFalse(profile.resolve("gapless").enabled)
        XCTAssertEqual(profile.resolve("other"), TrackFades(4000, 0))
        profile.set(nil, for: "gapless")
        XCTAssertEqual(profile.resolve("gapless"), TrackFades(4000, 0))
    }

    func testRefiningDurationOnlyChangesTheMixWhenARampMoves() {
        for intro in [0, 500] {
            let normal = FadeWindow(TrackFades(intro, 0), duration: 216)
            let armed = FadeWindow(TrackFades(intro, 2000), duration: 216.014, keepTail: true)
            let fallback = FadeWindow(TrackFades(intro, 2000), duration: 216.014)
            XCTAssertTrue(normal.sameRamps(as: armed))
            XCTAssertTrue(armed.sameRamps(as: normal))
            XCTAssertFalse(armed.sameRamps(as: fallback))
            XCTAssertFalse(fallback.sameRamps(as: FadeWindow(TrackFades(intro, 2000), duration: 216)))
            XCTAssertFalse(armed.sameRamps(as: FadeWindow(TrackFades(2000, 0), duration: 216.014)))
        }
    }

    func testShortTracksShareOnePeakWithoutOverlappingRamps() {
        let plan = FadeWindow(TrackFades(2000, 8000), duration: 2.5)
        XCTAssertEqual(plan.introEnd, 500_000)
        XCTAssertEqual(plan.tailStart, plan.introEnd)
        XCTAssertEqual(plan.end, 2_500_000)
        XCTAssertEqual(FadeWindow(TrackFades(8000, 0), duration: 1).introEnd, 1_000_000)
        XCTAssertEqual(FadeWindow(TrackFades(0, 8000), duration: 1).tailStart, 0)
    }

    func testManualSmoothRampsAreContiguousAndDoNotExceedOne() {
        let plan = FadeWindow(TrackFades(2000, 2000), duration: 4)
        var time: Int64 = 0
        var volume: Float = 0
        var samples = [Int64: Float]()
        plan.ramps { start, stop, from, to in
            XCTAssertEqual(time, start)
            XCTAssertEqual(volume, from)
            XCTAssertGreaterThan(stop, start)
            XCTAssertTrue((0...1).contains(to))
            time = stop
            volume = to
            samples[stop] = to
        }
        XCTAssertEqual(samples[500_000], 0.15625)
        XCTAssertEqual(samples[2_000_000], 1)
        XCTAssertEqual(samples[3_500_000], 0.15625)
        XCTAssertEqual(samples[4_000_000], 0)
        FadeWindow(TrackFades(500, 500), duration: 0.000003).ramps { start, stop, _, _ in
            XCTAssertGreaterThan(stop, start)
        }
    }

    func testMissingDurationKeepsIntroAndNeverSchedulesAnEarlyMute() {
        for duration in [0.0, -1.0, .nan, .infinity, Double.greatestFiniteMagnitude] {
            let plan = FadeWindow(TrackFades(500, 8000), duration: duration)
            XCTAssertEqual(plan.introEnd, 500_000)
            XCTAssertEqual(plan.tailStart, plan.end)
            XCTAssertFalse(FadeWindow(TrackFades(0, 8000), duration: duration).enabled)
        }
        let known = FadeWindow(TrackFades(500, 8000), duration: 125.125)
        XCTAssertEqual(known.tailStart, 117_125_000)
        XCTAssertEqual(known.end, 125_125_000)
    }
}
