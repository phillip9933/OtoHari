import Foundation
import XCTest
@testable import OtoHariCore

final class LibraryPlaylistPreviewTests: ClientFixture {
    func testPreviewKeepsEverySourceAndUsesCurrentListenersListsOnRetry() async throws {
        let id = "11111111-1111-4111-8111-111111111111"
        let device = DeviceList(id: try XCTUnwrap(UUID(uuidString: id)), title: "Ballads", rules: SmartRules(extras: [.genre: "Pop"]))
        let saved = #"{"playlists":[{"id":"g","name":"Weekly","kind":"weekly_mix"},{"id":"\#(id)","name":"Covers"}]}"#
        let smart = #"[{"id":"\#(id)","name":"Ambient","min_rating":4}]"#
        let session = try await fixture(providers, challenge, token, saved, "conflict", saved, smart, saved, smart)
            .link(name: "Phone") { _ in }
        let layout = HomeLayout(smart: [device])
        let partial = try await session.librarySection(.playlists, layout: layout)
        XCTAssertTrue(partial.playlistsIncomplete)
        XCTAssertEqual(partial.picks.map { $0.pin.title }, ["Ballads", "Covers", "Weekly"])
        let preview = try await session.librarySection(.playlists, layout: layout)
        XCTAssertFalse(preview.playlistsIncomplete)
        XCTAssertEqual(preview.picks.map { $0.pin.title }, ["Ambient", "Ballads", "Covers", "Weekly"])
        XCTAssertEqual(Set(preview.picks.map { $0.pin.id }).count, 4)
        XCTAssertEqual(preview.picks.last?.shelf, "Generated playlists")
        let emptyLayout = try await session.librarySection(.playlists)
        XCTAssertFalse(emptyLayout.picks.contains { $0.pin.kind == .localSmart })
    }
}
