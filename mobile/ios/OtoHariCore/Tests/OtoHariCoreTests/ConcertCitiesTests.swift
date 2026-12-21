import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

private let tokyo = ConcertCity(name: "Tokyo", countryCode: "JP", latitude: 35.5, longitude: 139.5, radius: 20.75)
private let osaka = ConcertCity(name: "Osaka", countryCode: nil, latitude: 34.7, longitude: 135.5, radius: 32)
private let nara = ConcertCity(name: "Nara", countryCode: "JP", latitude: 34.68, longitude: 135.8, radius: 16)

private struct Cities: Codable { let items: [ConcertCity] }

private func cities(_ items: ConcertCity...) throws -> String {
    String(decoding: try JSONEncoder().encode(Cities(items: items)), as: UTF8.self)
}

final class ConcertCitiesClientTests: ClientFixture {
    func testCityQueryCountsMatchTheServer() {
        XCTAssertNil(concertCityQuery(" 𠮷 "))
        XCTAssertEqual(concertCityQuery("  𠮷野 "), "𠮷野")
        let limit = String(repeating: "𠮷野", count: 50)
        XCTAssertEqual(concertCityQuery(limit), limit)
        XCTAssertNil(concertCityQuery(limit + "市"))
    }

    func testConcertSearchAndMergeFromAnotherDevice() async throws {
        let query = #"{"items":[{"name":" Osaka ","country":"Japan","region":"Kansai","latitude":34.7,"longitude":135.5}]}"#
        let updated = ConcertCity(name: "Nara", countryCode: "JP", latitude: 34.68, longitude: 135.8, radius: 21.5)
        let resized = ConcertCity(name: "Tokyo", countryCode: "JP", latitude: 35.5, longitude: 139.5, radius: 80)
        let api = try await fixture(providers, challenge, token, cities(tokyo, nara), query,
                                    cities(updated, tokyo), cities(updated, resized, osaka)).link(name: "TV") { _ in }
        let plan = try await api.concertCities()
        var draft = try XCTUnwrap(plan)
        try await api.saveConcertCities(draft)
        XCTAssertEqual(calls.count, 4)
        let matches = try await api.searchCities("  大阪 + &  ")
        XCTAssertEqual(matches.first?.label, "Osaka, Kansai, Japan")
        XCTAssertEqual(matches.first?.city, osaka)
        let url = try XCTUnwrap(calls.last?.url)
        XCTAssertEqual(url.path, "/dn/api/v3/following/concerts/city-search")
        XCTAssertTrue(url.absoluteString.contains("%2B"))
        XCTAssertEqual(URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first?.value, "大阪 + &")
        draft.resize(tokyo, km: 80)
        draft.add(osaka)
        draft.add(osaka)
        XCTAssertTrue(draft.radii(resized).contains(20.75))
        try await api.saveConcertCities(draft)
        XCTAssertEqual(calls.suffix(4).compactMap(\.httpMethod), ["GET", "GET", "GET", "PUT"])
        let call = try XCTUnwrap(calls.last)
        XCTAssertEqual(call.url?.path, "/dn/api/v3/following/concerts/cities")
        XCTAssertEqual(call.value(forHTTPHeaderField: "Authorization"), "Bearer test")
        XCTAssertEqual(try JSONDecoder().decode(Cities.self, from: XCTUnwrap(call.httpBody)).items, [updated, resized, osaka])
    }

    func testRetryChecksTheFirstSaveWithoutReplacingNewCities() async throws {
        let api = try await fixture(providers, challenge, token, cities(tokyo), cities(tokyo), "{}",
                                    cities(nara, tokyo, osaka)).link(name: "TV") { _ in }
        let original = try await api.concertCities()
        var draft = try XCTUnwrap(original)
        draft.add(osaka)
        do { try await api.saveConcertCities(draft); XCTFail() } catch DNError.invalidResponse {}
        try await api.saveConcertCities(draft)
        XCTAssertEqual(calls.dropFirst(3).compactMap(\.httpMethod), ["GET", "GET", "PUT", "GET"])
    }

    func testConcertConflictAndLimitDoNotOverwrite() async throws {
        let changed = ConcertCity(name: "Tokyo", countryCode: "JP", latitude: 35.5, longitude: 139.5, radius: 64)
        let api = try await fixture(providers, challenge, token, cities(tokyo), cities(changed), cities(), cities())
            .link(name: "TV") { _ in }
        let original = try await api.concertCities()
        var draft = try XCTUnwrap(original)
        draft.remove(tokyo)
        do { try await api.saveConcertCities(draft); XCTFail() } catch is AnswerChanged {}
        draft.add(changed)
        XCTAssertFalse(draft.dirty)
        draft.resize(tokyo, km: 80)
        do { try await api.saveConcertCities(draft); XCTFail() } catch is AnswerChanged {}
        draft.remove(draft.items[0])
        try await api.saveConcertCities(draft)
        XCTAssertEqual(calls.dropFirst(3).compactMap(\.httpMethod), Array(repeating: "GET", count: 4))
        let many = (0..<50).map { ConcertCity(name: "City", countryCode: nil, latitude: Double($0), longitude: 0, radius: 16) }
        var full = try ConcertPlan(many)
        XCTAssertTrue(full.full)
        full.add(tokyo)
        XCTAssertEqual(full.items.count, 50)
        var adding = try ConcertPlan([])
        adding.add(tokyo)
        XCTAssertThrowsError(try adding.merge(many))
    }

    func testUnsupportedAndMalformedConcertCities() async throws {
        let single = try cities(tokyo)
        let api = try await fixture(providers, challenge, token, "missing", cities(tokyo, tokyo),
            single.replacingOccurrences(of: "20.75", with: "true"), single.replacingOccurrences(of: "20.75", with: "501"),
            single.replacingOccurrences(of: "20.75", with: #"20.75,"zone":"east""#), "throttle", "expired-session")
            .link(name: "TV") { _ in }
        let result = try await api.concertCities()
        XCTAssertNil(result)
        for _ in 0..<4 {
            do { _ = try await api.concertCities(); XCTFail("Unexpected editable plan") } catch {}
        }
        do { _ = try await api.searchCities(" x "); XCTFail() } catch DNError.invalidResponse {}
        do { _ = try await api.searchCities("test"); XCTFail() } catch DNError.invalidResponse {}
        do { try await api.markFollowingSeen(.concerts); XCTFail() } catch DNError.signedOut {}
    }

    func testOnlyFullFollowingViewsAcknowledgeLists() async throws {
        let api = try await fixture(providers, challenge, token, #"{"items":[],"configured":false}"#, #"{"items":[{}]}"#,
            #"{"items":[{"artist_name":"A"}]}"#, #"{"items":[{"title":"New"}]}"#, #"{"count":0}"#, "missing", "throttle")
            .link(name: "TV") { _ in }
        let off = try await api.explore(.concerts)
        let partial = try await api.explore(.releases)
        XCTAssertNil(off.seenSection)
        XCTAssertNil(partial.seenSection)
        let events = try await api.explore(.concerts)
        let albums = try await api.explore(.releases)
        try await api.markFollowingSeen(.following)
        XCTAssertEqual(calls.dropFirst(3).compactMap(\.httpMethod), Array(repeating: "GET", count: 4))
        try await api.markFollowingSeen(XCTUnwrap(events.seenSection))
        try await api.markFollowingSeen(XCTUnwrap(albums.seenSection))
        XCTAssertEqual(calls.suffix(2).compactMap { $0.url?.path },
            ["/dn/api/v3/following/concerts/seen", "/dn/api/v3/following/new-releases/seen"])
        XCTAssertTrue(calls.suffix(2).allSatisfy { $0.httpMethod == "POST" && $0.httpBody == nil })
        do { try await api.markFollowingSeen(.concerts); XCTFail() } catch DNError.invalidResponse {}
    }
}
