import XCTest
@testable import OtoHariCore

final class LibraryCurationTests: XCTestCase {
    func testPermissionRolesMatchDroppedNeedleAccessControl() {
        XCTAssertTrue(LibraryPermissions(role: "admin").isAdmin)
        XCTAssertTrue(LibraryPermissions(role: "admin").canCurate)
        XCTAssertFalse(LibraryPermissions(role: "trusted").isAdmin)
        XCTAssertTrue(LibraryPermissions(role: "trusted").canCurate)
        XCTAssertFalse(LibraryPermissions(role: "user").canCurate)
    }

    func testEditionStatusStateFlags() {
        let unconfirmed = LibraryEditionStatus(
            albumId: "a1", state: "unconfirmed", identityRevision: 3,
            releaseMbid: "11111111-1111-1111-1111-111111111111",
            canUndo: false, writing: false, identifying: false, reason: ""
        )
        XCTAssertTrue(unconfirmed.canConfirm)
        XCTAssertFalse(unconfirmed.canReset)

        let chosen = LibraryEditionStatus(
            albumId: "a1", state: "chosen", identityRevision: 4,
            releaseMbid: "22222222-2222-2222-2222-222222222222",
            canUndo: true, writing: false, identifying: false, reason: ""
        )
        XCTAssertFalse(chosen.canConfirm)
        XCTAssertTrue(chosen.canReset)
        XCTAssertTrue(chosen.canUndo)
    }
}
