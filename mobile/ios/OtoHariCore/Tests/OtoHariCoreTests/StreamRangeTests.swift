import XCTest
@testable import OtoHariPlayback

final class StreamRangeTests: XCTestCase {
    func testRangeAfterSeek() throws {
        let range = try XCTUnwrap(StreamRange(status: 206, header: "bytes 42-99/100", offset: 42, length: 58, coding: nil))
        XCTAssertEqual(range.start, 42)
        XCTAssertEqual(range.end, 100)
        XCTAssertEqual(range.total, 100)
    }

    func testInvalidRange() {
        for header in ["bytes 0-99/100", "bytes 42-100/100", "bytes 42-99/*", "bytes 42-41/100"] {
            XCTAssertNil(StreamRange(status: 206, header: header, offset: 42, length: -1, coding: nil))
        }
        XCTAssertNil(StreamRange(status: 200, header: nil, offset: 42, length: 88, coding: nil))
        XCTAssertNil(StreamRange(status: 206, header: "bytes 42-99/100", offset: 42, length: 42, coding: nil))
        XCTAssertNil(StreamRange(status: 200, header: nil, offset: 0, length: 88, coding: "gzip"))
    }
}
