import XCTest
@testable import OtoHariCore

final class OwnedReleasesClientTests: ClientFixture {
    private var ownedID: String { "12345678-1234-1234-1234-123456789abc" }
    private var ownedArtist: Pin { Pin(.artist, "art", "Artist", radioID: ownedID) }
    private var releaseDoc: String { #"{"complete":true,"items":[{"id":"\#(ownedID)","primary_type":"EP","secondary_types":[]}]}"# }
    private var ownedRow: String { #"{"id":"l","title":"Record","artist_name":"Artist","release_group_mbid":"\#(ownedID.uppercased())"}"# }
    private var sparseAlbumPage: String { #"{"items":[{"id":"u","title":"Missing","artist_name":"Artist"}],"next":"a"}"# }

    func testDetailCursorUsesOriginalArtistSearchAndScope() async throws {
        let session = try await fixture(providers, challenge, token, #"{"items":[{"id":"one","name":"A"}],"next":"n+1"}"#,
                                        #"{"items":[{"id":"two","name":"A2"}]}"#).link(name: "TV") { _ in }
        let search = BrowseSource(.artists, query: "R+B", artistScope: .contributors)
        let page = try await search.load(session, layout: HomeLayout())
        let pins = page.picks.map(\.pin)
        let pin = try XCTUnwrap(pins.first)
        let run = try XCTUnwrap(DetailSequence(pin, pins: pins, source: search, picks: page.picks, cursor: page.next))
        let ticket = try XCTUnwrap(run.request)
        let more = try await search.load(session, layout: HomeLayout(), cursor: ticket.cursor, owned: page.owned)
        let extended = try XCTUnwrap(run.extending(ticket, page: more))
        XCTAssertEqual(extended.run.next?.key, "two")
        XCTAssertNil(extended.run.request)
        let url = try XCTUnwrap(calls.last?.url?.absoluteString)
        XCTAssertTrue(url.contains("scope=contributors"))
        XCTAssertTrue(url.contains("q=R%2BB"))
        XCTAssertTrue(url.contains("after=n%2B1"))
    }

    func testLibraryTypesSkipSparsePagesAndKeepClassificationForLoadMore() async throws {
        let session = try await fixture(providers, challenge, token, releaseDoc, sparseAlbumPage,
            #"{"items":[\#(ownedRow),\#(ownedRow)],"next":"b"}"#, #"{"items":[\#(ownedRow)]}"#).link(name: "TV") { _ in }
        let source = BrowseSource(.artists, detail: ownedArtist, artistSection: .albums, release: .eps)
        let page = try await source.load(session, layout: HomeLayout())
        XCTAssertEqual(page.picks.map { $0.pin.key }, ["l"])
        XCTAssertEqual(page.owned?.partial, false)
        XCTAssertEqual(calls[3].url?.path, "/dn/api/v3/artists/" + ownedID + "/owned-releases")
        XCTAssertTrue(calls.last?.url?.query?.contains("after=a") == true)
        let more = try await source.load(session, layout: HomeLayout(), cursor: page.next, owned: page.owned)
        XCTAssertTrue(calls.last?.url?.query?.contains("after=b") == true)
        XCTAssertEqual(calls.count, 7)
        XCTAssertNil(more.next)
    }

    func testLibraryCompilationPrecedenceAndFallbacks() {
        func classify(_ primary: String, _ tag: String = "", _ local: Bool = false) -> LibraryRelease {
            let doc: Row = ["items": [["id": ownedID, "primary_type": primary, "secondary_types": [tag]]]]
            return OwnedReleases(artist: "art", data: doc).type(["release_group_mbid": ownedID, "is_compilation": local])
        }
        XCTAssertEqual(classify("EP", "Live", true), .compilations)
        XCTAssertEqual(classify("Album", "Compilation"), .compilations)
        XCTAssertEqual(classify("Album", "Remix"), .other)
        XCTAssertEqual(classify("Broadcast"), .other)
        XCTAssertEqual(classify("Album"), .albums)
        XCTAssertEqual(classify("Single"), .singles)
        XCTAssertEqual(classify(""), .unknown)
    }

    func testMissingTypesKeepLocalAlbumsAndCursorLoopsFail() async throws {
        let session = try await fixture(providers, challenge, token, "{}", #"{"items":[\#(ownedRow)]}"#,
            releaseDoc, sparseAlbumPage, sparseAlbumPage).link(name: "TV") { _ in }
        let page = try await BrowseSource(.artists, detail: ownedArtist, artistSection: .albums, release: .unknown)
            .load(session, layout: HomeLayout())
        XCTAssertEqual(page.owned?.partial, true)
        XCTAssertEqual(page.picks.map { $0.pin.key }, ["l"])
        do {
            _ = try await BrowseSource(.artists, detail: ownedArtist, artistSection: .albums, release: .eps)
                .load(session, layout: HomeLayout())
            XCTFail("Repeated cursor")
        } catch DNError.invalidResponse {}
    }
}
