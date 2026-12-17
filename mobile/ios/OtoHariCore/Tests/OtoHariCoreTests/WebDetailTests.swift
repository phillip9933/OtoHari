import XCTest
@testable import OtoHariCore

final class WebDetailTests: XCTestCase {
    func testOnlyOnlineWebResourcesUseTheConfiguredServer() throws {
        let root = "https://example.test:4443/sub/dn"
        let client = try DroppedNeedle(address: root + "/", clientID: "otohari")
        let session = DroppedNeedle.LibrarySession(client: client, token: "private", device: "phone")
        func link(_ kind: Pin.Kind, _ key: String = "123") -> String? {
            session.webPage(Pin(kind, key, "Example"))?.absoluteString
        }
        XCTAssertEqual(link(.album), root + "/library/albums/123")
        XCTAssertEqual(link(.artist), root + "/library/artists/123")
        XCTAssertEqual(link(.playlist, "雪 ?#"), root + "/playlists/%E9%9B%AA%20%3F%23")
        let group = "12ab0000-0000-0000-0000-000000000001"
        XCTAssertEqual(session.webAlbum(group)?.absoluteString, root + "/album/" + group)
        XCTAssertNil(session.webAlbum("not-a-group"))
        for kind in [Pin.Kind.smart, .localSmart, .mix] { XCTAssertNil(link(kind)) }
        for key in ["..", "%2F", " ", "https://other.test", "a\nb"] { XCTAssertNil(link(.album, key)) }
        XCTAssertEqual(session.connectedAddress, root)
        XCTAssertEqual(session.webTools.count, 8)
        XCTAssertTrue(session.webTools.allSatisfy { $0.1.absoluteString.components(separatedBy: "#")[0] == root + "/profile" })
        let tools = session.webToolGroups(admin: true).flatMap(\.links)
        XCTAssertEqual(tools.count, 47)
        XCTAssertTrue(tools.allSatisfy { $0.1.absoluteString.hasPrefix(root + "/") && !$0.1.absoluteString.contains("private") })
        XCTAssertEqual(tools.first { $0.0 == "Security" }?.1.absoluteString, root + "/settings?tab=security")
        XCTAssertEqual(session.webToolGroups(admin: false).last?.links.map { $0.0 }, ["Home", "Discover"])
        session.policy.offlineOnly = true
        XCTAssertTrue(session.webToolGroups(admin: true).isEmpty)
        XCTAssertTrue(session.webTools.isEmpty)
        XCTAssertNil(link(.artist))
        XCTAssertNil(session.webAlbum(group))
    }
}
