import XCTest
import OtoHariCore

final class SeekTests: XCTestCase {
    func testChangingOccurrenceOrLengthInvalidatesSeek() throws {
        let id = UUID()
        let preview = try XCTUnwrap(SeekPreview(id: id, start: 14, length: 40))
        XCTAssertNil(SeekPreview(id: id, start: 0, length: .nan))
        XCTAssertNil(preview.commit(14, current: id, length: 40))
        XCTAssertEqual(preview.move(14, forward: false, large: false), 9)
        XCTAssertEqual(preview.move(14, forward: false, large: true), 0)
        XCTAssertEqual(preview.move(14, forward: true, large: true), 39.999, accuracy: 0.00001)
        XCTAssertNil(preview.commit(39, current: id, length: 32))
        XCTAssertNil(preview.commit(9, current: UUID(), length: 40))
        XCTAssertEqual(preview.commit(9, current: id, length: 40), 9)
    }
}
