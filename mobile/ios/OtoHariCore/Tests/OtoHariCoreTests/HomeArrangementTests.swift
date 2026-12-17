import XCTest
@testable import OtoHariCore

final class HomeArrangementTests: XCTestCase {
    func testEditorOffersEverySectionOnce() {
        let choices = ShelfCategory.allCases.flatMap { $0.shelves }
        XCTAssertEqual(choices.count, HomeShelf.allCases.count)
        XCTAssertEqual(Set(choices), Set(HomeShelf.allCases))
        for shelf in choices {
            let layout = HomeLayout(recent: false, shelves: [shelf])
            XCTAssertEqual(HomeArrangement(code: HomeArrangement(layout).code)?.shelves, [shelf])
        }
    }

    func testSameCodesAsAndroid() {
        XCTAssertEqual(Set(HomeShelf.allCases), Set(HomeArrangement.slots))
        let all = HomeArrangement(HomeLayout(shelves: HomeArrangement.slots))
        XCTAssertEqual(HomeArrangement(code: "BABC-DEFG-HJKM-NPQR-STUV-WXYZ-B")?.shelves, Array(HomeArrangement.slots.prefix(23)))
        XCTAssertEqual(HomeArrangement(code: "DABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-678C")?.shelves, Array(HomeArrangement.slots.prefix(30)))
        XCTAssertEqual(HomeArrangement(code: "FABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-EY")?.shelves, Array(HomeArrangement.slots.prefix(35)))
        XCTAssertEqual(HomeArrangement(code: "FABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-E9F9-G9H9-J9K9-M9N9-P9Q9-R9S9-T9UZ")?.shelves, Array(HomeArrangement.slots.prefix(48)))
        XCTAssertEqual(HomeArrangement(code: "HABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-E9F9-G9H9-J9K9-M9N9-P9Q9-R9S9-T9U9-V9W9-X9YM")?.shelves, Array(HomeArrangement.slots.prefix(52)))
        XCTAssertEqual(HomeArrangement(code: "KABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-E9F9-G9H9-J9K9-M9N9-P9Q9-R9S9-T9U9-V9W9-X9Y9-Z929")?.shelves, Array(HomeArrangement.slots.prefix(54)))
        XCTAssertEqual(HomeArrangement(code: "KABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-E9F9-G9H9-J9K9-M9N9-P9Q9-R9S9-T9U9-V9W9-X9Y9-Z929-3E")?.shelves, Array(HomeArrangement.slots.prefix(55)))
        XCTAssertEqual(HomeArrangement(code: "KABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-E9F9-G9H9-J9K9-M9N9-P9Q9-R9S9-T9U9-V9W9-X9Y9-Z929-3949")?.shelves, Array(HomeArrangement.slots.prefix(56)))
        XCTAssertEqual(HomeArrangement(code: "KABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-E9F9-G9H9-J9K9-M9N9-P9Q9-R9S9-T9U9-V9W9-X9Y9-Z929-3949-5N")?.shelves, Array(HomeArrangement.slots.prefix(57)))
        XCTAssertEqual(HomeArrangement(code: "KABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-E9F9-G9H9-J9K9-M9N9-P9Q9-R9S9-T9U9-V9W9-X9Y9-Z929-3949-5969-7T")?.shelves, Array(HomeArrangement.slots.prefix(59)))
        XCTAssertEqual(HomeArrangement(code: "KABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-E9F9-G9H9-J9K9-M9N9-P9Q9-R9S9-T9U9-V9W9-X9Y9-Z929-3949-5969-7989")?.shelves, Array(HomeArrangement.slots.prefix(60)))
        XCTAssertEqual(all.code, "KABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-E9F9-G9H9-J9K9-M9N9-P9Q9-R9S9-T9U9-V9W9-X9Y9-Z929-3949-5969-7989-9P")
        XCTAssertLessThanOrEqual(all.code.count, HomeArrangement.inputLimit)
        XCTAssertNil(HomeArrangement(code: all.code.replacingOccurrences(of: "6789", with: "6889")))
        XCTAssertEqual(all, HomeArrangement(code: all.code.lowercased().replacingOccurrences(of: "-", with: " ")))
        XCTAssertEqual(HomeArrangement.presets.map { $0.1.code }, ["BQCM-PS", "AAWB-XY3", "BRDE-NJKK"])
        XCTAssertEqual(HomeArrangement(code: "AZ6")?.shelves, [.highlights])
        XCTAssertEqual(HomeArrangement(code: "BABC-DEFG-HJKM-NPQR-STUV-WXY3")?.shelves, Array(HomeArrangement.slots.prefix(22)))
        XCTAssertEqual(HomeArrangement(HomeLayout(recent: false)).code, "AA")
    }

    func testPreservesLocalDataAndRejectsMistakes() throws {
        let home = HomeLayout(pins: [Pin(.mix, "private", "My mix")], shelves: [.popular])
        let change = try XCTUnwrap(HomeArrangement(code: "aawbxy3"))
        let result = change.applying(to: home)
        XCTAssertEqual(result.pins, home.pins)
        XCTAssertFalse(result.recent)
        XCTAssertEqual(result.shelves.last, .neverPlayed)
        XCTAssertEqual(HomeArrangement(home).applying(to: result), home)
        for raw in ["E95", "E9VT", "C9A9", "EA2", "E9B9-BY", "", "       ", "AAAB-XY3", "AABW-XY3", "AAAA", "A23", "CA", "ＡＡ", String(repeating: "-", count: 70) + "AA"] {
            XCTAssertNil(HomeArrangement(code: raw), raw)
        }
    }
}
