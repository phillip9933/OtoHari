import XCTest
import OtoHariCore

final class ParametricTests: XCTestCase {
    func testProfileLimitCountsUTF8BytesIncludingComments() throws {
        let line = "#" + String(repeating: "é", count: 127) + "\n"
        let text = "Preamp: 0 dB".padding(toLength: 255, withPad: " ", startingAt: 0) + "\n" + String(repeating: line, count: 63)
        XCTAssertEqual(text.utf8.count, 16_384)
        XCTAssertTrue(ParametricEQ.fitsProfile(text))
        XCTAssertTrue(try ParametricEQ.importAPO(text).bands.isEmpty)
        XCTAssertFalse(ParametricEQ.fitsProfile(text + "#"))
        XCTAssertThrowsError(try ParametricEQ.importAPO(text + "#")) { error in
            XCTAssertEqual((error as? ParametricEQ.Problem)?.reason, "size")
            XCTAssertEqual((error as? ParametricEQ.Problem)?.line, 0)
        }
    }

    func testActiveFilterCountMatchesPreviewSections() throws {
        let flat = "Filter 1: ON PK Fc 1000 Hz Gain 0 dB Q 1"
        XCTAssertEqual(try ParametricEQ.importAPO(flat).activeFilterCount, 0)
        let profile = try ParametricEQ.importAPO(flat + "\nFilter 2: OFF PK Fc 2000 Hz Gain 5 dB Q 2" +
            "\nFilter 3: ON PK Fc 4000 Hz Gain -3 dB Q 1")
        XCTAssertEqual(profile.activeFilterCount, 1)
        XCTAssertEqual(profile.plan(sampleRate: 48000, enabled: true).sections.count, profile.activeFilterCount)
        XCTAssertEqual(try ParametricEQ.importAPO(profile.exportAPO()).bands.count, 3)
    }

    func testFlatSweepIsLogarithmicAndIgnoresDisabledBands() throws {
        let flat = try ParametricEQ(preampDB: 0, bands: []).filterResponse
        XCTAssertEqual(flat.count, 241)
        XCTAssertEqual(flat.first?.hz, 20)
        XCTAssertEqual(flat[80].hz, 200, accuracy: 1e-8)
        XCTAssertEqual(flat[160].hz, 2000, accuracy: 1e-8)
        XCTAssertEqual(flat.last?.hz, 20_000)
        XCTAssertTrue(flat.allSatisfy { $0.db == 0 })
        let disabled = try ParametricEQ.Band(number: 1, enabled: false, hz: 1000, gainDB: 12, q: 1)
        XCTAssertEqual(flat, try ParametricEQ(preampDB: -3, bands: [disabled]).filterResponse)
    }

    func testFiltersIncludeNarrowCentersAndIgnorePreamp() throws {
        let peak = try ParametricEQ.Band(number: 1, enabled: true, hz: 1000, gainDB: 6, q: 20)
        let curve = try ParametricEQ(preampDB: 0, bands: [peak]).filterResponse
        XCTAssertEqual(try XCTUnwrap(curve.first { $0.hz == peak.hz }).db, 6, accuracy: 1e-7)
        XCTAssertEqual(curve, try ParametricEQ(preampDB: -12, bands: [peak]).filterResponse)
        let cut = try ParametricEQ.Band(number: 2, enabled: true, hz: 1000, gainDB: -6, q: 20)
        let notch = try ParametricEQ(preampDB: 0, bands: [cut]).filterResponse
        XCTAssertEqual(try XCTUnwrap(notch.first { $0.hz == cut.hz }).db, -6, accuracy: 1e-7)
        let pair = try ParametricEQ(preampDB: 0, bands: [peak, cut]).filterResponse
        XCTAssertEqual(curve.count, pair.count)
        XCTAssertTrue(pair.allSatisfy { abs($0.db) < 1e-7 })
    }

    func testExtremeSettingsKeepFiniteOrderedSamples() throws {
        let bands = try (1...10).map { index in
            try ParametricEQ.Band(number: index, enabled: true, hz: index.isMultiple(of: 2) ? 20 : 20_000,
                                  gainDB: index.isMultiple(of: 2) ? 12 : -12, q: index.isMultiple(of: 2) ? 20 : 0.1)
        }
        let curve = try ParametricEQ(preampDB: 12, bands: bands).filterResponse
        XCTAssertTrue(curve.allSatisfy { (20...20_000).contains($0.hz) && $0.db.isFinite })
        XCTAssertTrue(zip(curve, curve.dropFirst()).allSatisfy { $0.0.hz < $0.1.hz })
        XCTAssertGreaterThan(try XCTUnwrap(curve.first).db, 59)
        XCTAssertLessThan(try XCTUnwrap(curve.last).db, -59)
    }

    func testProfileIsSeparateFromOutputCalibration() throws {
        let eq = try ParametricEQ.importAPO("Preamp: -2 dB\nFilter 1: ON PK Fc 9000 Hz Gain 4 dB Q 1")
        XCTAssertEqual(try ParametricEQ.importAPO(eq.exportAPO()), eq)
        XCTAssertEqual(eq.headroomDB, 2)
        XCTAssertEqual(eq.plan(sampleRate: 16000, enabled: true).bypass, .nyquist)
        var sound = SoundSettings()
        sound.parametric = eq
        XCTAssertTrue(sound.hasActiveEqualizer)
        XCTAssertNil(try JSONDecoder().decode(SoundSettings.self, from: JSONEncoder().encode(sound)).parametric)
        XCTAssertThrowsError(try ParametricEQ.importAPO("Include: test"))
    }
}
