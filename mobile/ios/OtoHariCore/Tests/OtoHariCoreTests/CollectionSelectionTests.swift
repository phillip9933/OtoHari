import XCTest
import Foundation
@testable import OtoHariCore

private let firstAlbum = Pin(.album, "a", "First")
private let secondArtist = Pin(.artist, "a", "Second")
private let trackRow = Pin(.track, "s", "Song")
private let sourceRows = [firstAlbum, secondArtist, trackRow, firstAlbum].map { Pick($0, "") }

private func selection() throws -> CollectionSelection {
    var draft = try XCTUnwrap(CollectionSelection(sourceRows, start: secondArtist))
    draft.toggle(0)
    return draft
}

final class CollectionSelectionClientTests: ClientFixture {
    func testDeviceAndServerSmartListsWithSameIDKeepIndependentRules() async throws {
        var filter = TrackFilter()
        filter.rating = 4
        let device = DeviceList(title: "Local", rules: SmartRules(filter: filter))
        let remote = Pin(.smart, device.pin.key, "Account")
        var draft = try XCTUnwrap(CollectionSelection([Pick(device.pin, ""), Pick(remote, "")]))
        draft.all()
        let page = #"{"items":[{"id":"s","title":"Song","artist_name":"Band","album_id":"a","album_title":"Album","duration_seconds":13.8}]}"#
        let api = try fixture(providers, challenge, token, page, page)
        let session = try await api.link(name: "TV") { _ in }
        let review = try await draft.review(session, layout: HomeLayout(smart: [device]))
        XCTAssertEqual(review.rows.map(\.durationSeconds), [13.8, 13.8])
        let query = URLComponents(url: calls[3].url!, resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertEqual(query?.first { $0.name == "rating" }?.value, "4")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/smart-playlists/" + device.pin.key + "/tracks")
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testCollectionSelectionKeepsAllPagesAndRepeatedTracks() async throws {
        let item = #"{"id":"s","title":"Song","album_id":"a","artist_name":"Artist","album_title":"Album"}"#
        let page = "{\"items\":[\(item)]}"
        let api = try fixture(providers, challenge, token, "{\"items\":[\(item)],\"next\":\"two\"}", page, page)
        let session = try await api.link(name: "TV") { _ in }
        let review = try await selection().review(session, layout: HomeLayout())
        XCTAssertEqual(review.selected().map(\.id), ["s", "s", "s"])
        let queries = calls.dropFirst(3).map { URLComponents(url: $0.url!, resolvingAgainstBaseURL: false)?.queryItems ?? [] }
        func values(_ key: String) -> [String?] { queries.map { $0.first { $0.name == key }?.value } }
        XCTAssertEqual(values("after"), [nil, "two", nil])
        XCTAssertEqual(values("artist_id"), ["a", "a", nil])
        XCTAssertEqual(values("album_id"), [nil, nil, "a"])
        XCTAssertEqual(values("sort").last ?? nil, "album")
    }
}

final class CollectionSelectionTests: XCTestCase {
    private func song(_ title: String) -> Track {
        Track(id: "s", title: title, artistName: "", albumId: "a", albumTitle: "")
    }

    func testCollectionSnapshotPreservesSelectionOrder() async throws {
        XCTAssertNil(CollectionSelection([Pick(trackRow, "")]))
        XCTAssertNil(CollectionSelection(sourceRows, start: trackRow))
        var draft = try selection()
        XCTAssertEqual(draft.first, 1)
        XCTAssertEqual(draft.count, 2)
        var review = try await draft.review { pin, _ in TrackPage(items: [self.song(pin.title)], next: nil) }
        XCTAssertEqual(review.selected().map(\.title), ["Second", "First"])
        review.toggle(0)
        XCTAssertEqual(review.selected().map(\.title), ["First"])
        draft.toggle(1)
        draft.toggle(-1)
        draft.toggle(2)
        XCTAssertEqual(draft.count, 1)
        draft.clear()
        XCTAssertEqual(draft.count, 0)
        draft.all()
        XCTAssertEqual(draft.first, 0)
        XCTAssertEqual(draft.count, 2)
    }

    func testShuffledAllKeepsEveryAlbumIntactInTrackOrder() async throws {
        let albums = (1...6).map { Pin(.album, "alb-\($0)", "Album \($0)") }
        let base = try XCTUnwrap(CollectionSelection(albums.map { Pick($0, "") }))
        let shuffled = base.shuffledAll()
        XCTAssertEqual(shuffled.count, 6)
        XCTAssertEqual(Set(shuffled.rows.map(\.id)), Set(albums.map(\.id)))
        let review = try await shuffled.review { pin, _ in
            TrackPage(items: [
                Track(id: "\(pin.key)-1", title: "\(pin.title) · 1", artistName: "", albumId: pin.key, albumTitle: pin.title),
                Track(id: "\(pin.key)-2", title: "\(pin.title) · 2", artistName: "", albumId: pin.key, albumTitle: pin.title)
            ], next: nil)
        }
        let tracks = review.selected()
        XCTAssertEqual(tracks.count, 12)
        for i in 0..<6 {
            let first = tracks[i * 2].id
            let second = tracks[i * 2 + 1].id
            XCTAssertEqual(first.dropLast(2), second.dropLast(2))
            XCTAssertTrue(first.hasSuffix("-1") && second.hasSuffix("-2"))
        }
    }

    func testNoPartialResultOnFailureEmptyCycleCancellationOrLimit() async throws {
        let draft = try selection()
        do {
            _ = try await draft.review { pin, _ in TrackPage(items: pin == secondArtist ? [self.song("s")] : [], next: nil) }
            XCTFail()
        } catch CollectionIssue.empty(let title) { XCTAssertEqual(title, "First") }
        do {
            _ = try await draft.review { _, cursor in TrackPage(items: [self.song("s")], next: cursor == "a" ? "b" : "a") }
            XCTFail()
        } catch DNError.invalidResponse {}
        do {
            _ = try await draft.review { _, _ in TrackPage(items: Array(repeating: self.song("s"), count: 5001), next: nil) }
            XCTFail()
        } catch CollectionIssue.limit {}
        for cancel in [false, true] {
            do {
                _ = try await draft.review { _, cursor in
                    if cursor == nil { return TrackPage(items: [self.song("s")], next: "two") }
                    if cancel { throw CancellationError() }
                    throw DNError.signedOut
                }
                XCTFail()
            } catch is CancellationError { XCTAssertTrue(cancel) }
            catch DNError.signedOut { XCTAssertFalse(cancel) }
        }
    }
}
