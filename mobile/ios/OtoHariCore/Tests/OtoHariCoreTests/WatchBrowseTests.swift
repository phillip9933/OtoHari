import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class WatchBrowseTests: XCTestCase {
    @MainActor func testLibraryOnlySendsDisplayLabelsAndOneUseChoices() async throws {
        let phone = PhoneBrowse<Pin>()
        let login = phone.startLogin()
        let playlist = Pin(.playlist, "private-id", "Road", "https://test.invalid/")
        let smart = Pin(.smart, "private-id", "Running")
        let album = Pin(.album, "private-album", "Album")
        let layout = HomeLayout(pins: [Pin(.artist, "unknown", "Artist"), playlist, smart,
                                       Pin(.localSmart, "removed", "Missing"),
                                       Pin(.playlist, "bad", "token: secret")])
        let data = try XCTUnwrap(phone.publishLibrary(login: login, layout: layout, recent: [playlist, album]))
        let watch = try XCTUnwrap(CompanionBrowse(data))
        XCTAssertEqual(watch.items.map(\.kind), [.playlist, .smart, .album])
        XCTAssertEqual(watch.items.map(\.title), ["Road", "Running", "Album"])
        let wire = String(decoding: data, as: UTF8.self)
        XCTAssertFalse(wire.contains("private") || wire.contains("invalid") || wire.contains("secret"))
        let command = try XCTUnwrap(watch.command(at: 1))
        XCTAssertTrue(watch.contains(command))
        XCTAssertFalse(watch.contains(Data()))
        var played = [Pin]()
        for expected in [true, false] {
            let playedNow = try await phone.choose(command, login: login, load: { $0 }, play: { played.append($0) })
            XCTAssertEqual(playedNow, expected)
        }
        XCTAssertEqual(played, [smart])
    }

    @MainActor func testBoundedAndExpiredBrowseCommands() async throws {
        let phone = PhoneBrowse<String>()
        let login = phone.startLogin()
        let now = ContinuousClock.now
        let choices = (0..<15).map {
            PhoneBrowse<String>.Candidate(identity: "id\($0)", kind: .album, title: String(repeating: "猫", count: 40), selection: "secret\($0)")
        }
        let data = try XCTUnwrap(phone.publish(login: login, pins: choices, recent: [], now: now))
        let watch = try XCTUnwrap(CompanionBrowse(data))
        XCTAssertEqual(watch.items.count, 12)
        XCTAssertTrue(watch.items.allSatisfy { $0.title.utf8.count <= 80 })
        XCTAssertNil(watch.command(at: 12))
        XCTAssertNil(CompanionBrowse(Data(repeating: 65, count: 4097)))
        let command = try XCTUnwrap(watch.command(at: 1))
        let obj = try XCTUnwrap(JSONSerialization.jsonObject(with: command) as? [String: Any])
        let ticket = try XCTUnwrap(obj["ticket"] as? String)
        XCTAssertEqual(Set(obj.keys), ["ticket", "index"])
        for raw in ["-1", "12", "true", "1.5", "1.0", "null", "1,\"index\":2", "1,\"id\":0"] {
            let bad = Data("{\"ticket\":\"\(ticket)\",\"index\":\(raw)}".utf8)
            let accepted = try await phone.choose(bad, login: login, load: { _ in XCTFail() }, play: { _ in XCTFail() })
            XCTAssertFalse(accepted)
        }
        let expired = try await phone.choose(command, login: login, now: { now.advanced(by: .seconds(120)) },
                                             load: { _ in XCTFail() }, play: { _ in XCTFail() })
        XCTAssertFalse(expired)
    }

    @MainActor func testRefreshOrAccountSwitchCancelsOutstandingPlay() async throws {
        let phone = PhoneBrowse<String>()
        let login = phone.startLogin()
        func refresh() throws -> Data {
            let pin = PhoneBrowse<String>.Candidate(identity: "one", kind: .playlist, title: "Road", selection: "id")
            let data = try XCTUnwrap(phone.publish(login: login, pins: [pin], recent: []))
            return try XCTUnwrap(CompanionBrowse(data)?.command(at: 0))
        }
        let cancelled = try await phone.choose(refresh(), login: login, load: { value in
            _ = try refresh()
            return value
        }, play: { _ in XCTFail() })
        XCTAssertFalse(cancelled)
        let switched = try await phone.choose(refresh(), login: login, load: { value in
            _ = phone.startLogin()
            return value
        }, play: { _ in XCTFail() })
        XCTAssertFalse(switched)
    }
}
