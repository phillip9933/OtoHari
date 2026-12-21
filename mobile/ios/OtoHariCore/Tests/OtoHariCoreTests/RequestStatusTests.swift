import XCTest
@testable import OtoHariCore

final class RequestStatusTests: XCTestCase {
    func testStatusCuesUseWireValuesAndPreserveRequestLabels() {
        let groups: [(StatusTone?, [String])] = [
            (.success, ["imported", "completed", "fulfilled"]),
            (.error, ["failed", "rejected"]),
            (.warning, ["incomplete", "partial", "awaiting_approval", "awaiting_review", "held_for_review",
                        "request_quota_full", "storage_full", "no_download_source", "retrying"]),
            (.info, ["processing", "importing", "downloading", "watching"]),
            (nil, ["searching", "stopped", "cancelled", "cancelling", "pending", "queued", "waiting_to_start"])
        ]
        for (tone, keys) in groups {
            for key in keys {
                let entry = RequestEntry(["status": key], viewer: nil, lane: .mine, page: 1)
                XCTAssertEqual(entry.state.rawValue, key)
                XCTAssertEqual(entry.state.tone, tone, key)
                XCTAssertNotEqual(entry.status, "Status unavailable", key)
            }
        }
        XCTAssertEqual(RequestEntry(["status": "rejected"], viewer: nil, lane: .history, page: 1).status, "Declined")
    }

    func testStaleTasksCannotOverrideApprovalOrCompletionAndMissingStatusIsNeutral() {
        func entry(_ state: String, _ task: String = "", _ waiting: String = "", _ progress: Any = 24.5) -> RequestEntry {
            RequestEntry(["status": state, "task_state": task, "waiting_reason": waiting, "progress": progress],
                         viewer: nil, lane: .mine, page: 1)
        }
        XCTAssertEqual(entry("pending", "awaiting_review").status, "Waiting for release selection")
        XCTAssertEqual(entry("queued", "downloading").progress, 24)
        XCTAssertEqual(entry("pending", "", "storage_full").state, .storageFull)
        XCTAssertEqual(entry("pending", "", "storage_full").status, "Waiting for storage space")
        XCTAssertEqual(entry("awaiting_approval", "downloading").state, .awaitingApproval)
        XCTAssertNil(entry("awaiting_approval", "downloading").progress)
        XCTAssertEqual(entry("imported", "downloading", "storage_full").state, .imported)
        XCTAssertNil(entry("downloading", "", "", true).progress)
        XCTAssertEqual(entry("new_value", "downloading").status, "Status unavailable")
        XCTAssertNil(entry("new_value", "downloading").state.tone)
    }
}
