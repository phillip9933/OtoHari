#if os(iOS) || os(tvOS)
import SwiftUI
import XCTest
@testable import OtoHariListening

final class PresentedBindingTests: XCTestCase {
    @MainActor
    func testOutgoingControlsCannotCrashRestoreOrOverwriteTheNextItem() throws {
        struct Draft: Equatable { var field: String; var size: Int }
        var draft: Draft? = Draft(field: "play", size: 20)
        let parent = Binding(get: { draft }, set: { draft = $0 })
        let child = try XCTUnwrap(parent.whilePresented(matching: { $0.field == $1.field }))
        child.size.wrappedValue = 24
        XCTAssertEqual(draft?.size, 24)
        XCTAssertEqual(child.wrappedValue.size, 24)
        draft = nil
        XCTAssertEqual(child.wrappedValue.field, "play")
        child.size.wrappedValue = 25
        XCTAssertNil(draft)
        XCTAssertNil(parent.whilePresented())
        draft = Draft(field: "clock", size: 32)
        XCTAssertEqual(child.wrappedValue.field, "play")
        child.size.wrappedValue = 26
        XCTAssertEqual(draft, Draft(field: "clock", size: 32))
    }
}
#endif
