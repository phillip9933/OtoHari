import XCTest
@testable import OtoHariCore

final class HeadphoneEQTests: XCTestCase {
    func testIndexOnlyAcceptsMatchingModelsAndSafeRelativePaths() {
        let models = HeadphoneModel.parse("""
        - [Sample WH-100 ANC](./Lab/over-ear/Sample%20WH-100%20ANC)
        - [Sample WH-100](./Lab/over-ear/Sample%20WH-100)
        - [Bad](https://other.invalid/x)
        - [Bad](./%2e%2e/test/Bad)
        - [Other](./Lab/test/Bad)
        - [Bad](./Lab/test%2Fmore/Bad)
        """)
        XCTAssertEqual(models.count, 2)
        XCTAssertEqual(HeadphoneModel.search(models, query: "wh100").first?.name, "Sample WH-100")
        XCTAssertTrue(HeadphoneModel.search(models, query: "My own device").isEmpty)
    }

    func testProfileRequiresAllTenCompatibleFilters() throws {
        let bands = try SoundSettings.bandFrequencies.enumerated().map { i, hz in
            try ParametricEQ.Band(number: i + 1, enabled: true, hz: Double(hz), gainDB: 1.1, q: 1.41)
        }
        XCTAssertNil(try HeadphoneEQ("Partial", profile: ParametricEQ(preampDB: -2, bands: Array(bands.dropLast()))))
        XCTAssertNil(try HeadphoneEQ("Mismatch", profile: ParametricEQ(preampDB: -2, bands: bands.reversed())))
        let eq = try HeadphoneEQ("Compatible", profile: ParametricEQ(preampDB: -2, bands: bands))
        XCTAssertEqual(eq?.profile.bands.last?.gainDB, 1.1)
    }
}
