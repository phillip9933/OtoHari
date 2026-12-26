import Foundation
import XCTest
@testable import OtoHariCore

final class InstalledNotesTests: XCTestCase {
    func testNotesUseThePrivateCandidateTag() {
        XCTAssertEqual(InstalledNotes.tag, "ios-v2.1.0-alpha.1")
    }

    func testVersionScopedCacheWorksOfflineAndDistinguishesWithdrawalFromOutage() async throws {
        let suite = "notes-tests-" + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let now = Date(timeIntervalSince1970: 1234567)
        var reads = 0
        func read(_ seconds: Double, online: Bool = true, status: Int = 200, text: String = "Updated",
                  tag: String = InstalledNotes.tag) async -> String? {
            await InstalledNotes.load(online: online, now: now.addingTimeInterval(seconds), defaults: defaults) {
                reads += 1
                return (status, try JSONSerialization.data(withJSONObject: ["tag_name": tag, "draft": false, "body": text]))
            }
        }
        let initial = await read(0, online: false)
        XCTAssertNil(initial)
        XCTAssertEqual(reads, 0)
        let first = await read(0, text: "First")
        let fresh = await read(86399)
        let offline = await read(90000, online: false)
        XCTAssertEqual([first, fresh, offline], ["First", "First", "First"])
        XCTAssertEqual(reads, 1)
        let unavailable = await read(86400, status: 503)
        let wrong = await read(86401, tag: "android-v" + InstalledNotes.version)
        XCTAssertEqual([unavailable, wrong], ["First", "First"])
        XCTAssertEqual(reads, 3)
        let withdrawn = await read(86402, status: 404)
        let gone = await read(86403, online: false)
        XCTAssertNil(withdrawn)
        XCTAssertNil(gone)
        let published = await read(86404)
        XCTAssertEqual(published, "Updated")
        XCTAssertEqual(reads, 5)
        let cleared = await read(172804, text: "  ")
        let blank = await read(172805)
        XCTAssertNil(cleared)
        XCTAssertNil(blank)
        XCTAssertEqual(reads, 6)
    }

    func testOnlyInstalledPublicVersionWithBoundedText() throws {
        func notes(_ tag: String, _ draft: Bool = false, _ body: String = "New") throws -> String {
            try InstalledNotes.parse(JSONSerialization.data(withJSONObject: ["tag_name": tag, "draft": draft, "body": body]))
        }
        XCTAssertThrowsError(try notes("ios-v1.8.0"))
        XCTAssertThrowsError(try notes(InstalledNotes.tag, true))
        XCTAssertEqual(try notes(InstalledNotes.tag, false, "New\u{202e} "), "New")
        XCTAssertEqual(try notes(InstalledNotes.tag, false, String(repeating: "a", count: 9001)).count, 8000)
        XCTAssertThrowsError(try InstalledNotes.parse(Data(count: 524289)))
    }
}
