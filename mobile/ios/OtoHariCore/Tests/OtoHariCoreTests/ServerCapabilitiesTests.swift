import XCTest
import Foundation
@testable import OtoHariCore

final class ServerCapabilitiesTests: ClientFixture {
    func testUnknownAndOlderVersionsDoNotEnableWrites() {
        for value in ["", "3.5.99", "3.6", "3.6.0-dev", "3.6.0.1", "x3.6.0"] { XCTAssertFalse(supports36Contract(value)) }
        for value in ["3.6.0", "v3.6.1", "3.10.0+local"] { XCTAssertTrue(supports36Contract(value)) }
    }

    func testMeasurementsRequireSupportAndRoundTripWithoutSoundIndex() throws {
        let fields = RuleField.allCases.filter { $0.mastering }
        XCTAssertEqual(fields.count, 5)
        for field in fields {
            XCTAssertFalse(field.available(nil, extendedRules: true, soundTags: false))
            XCTAssertTrue(field.available(nil, extendedRules: true, soundTags: false, measurements: true))
            XCTAssertFalse(field.available(.albums, extendedRules: true, soundTags: true, measurements: true))
            XCTAssertTrue(field.rule().valid)
        }
        let text = """
        {"sort":"dynamic_range","order":"desc","rule_group":{"match":"all","rules":[
          {"field":"dynamic_range","op":"at_least","value":10},{"field":"loudness_range","op":"is","value":6},
          {"field":"plr","op":"at_most","value":60}],"groups":[{"match":"any","rules":[
          {"field":"true_peak","op":"between","min":-60,"max":-1},{"field":"audio_health","value":"verified_lossless"}]}]}}
        """
        let row = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(text.utf8)) as? Row)
        let rules = try AccountRules(row: row)
        XCTAssertTrue(rules.usesMeasurements)
        XCTAssertFalse(rules.usesSoundTags)
        XCTAssertEqual(rules.sortKey, "dynamic_range")
        XCTAssertTrue(rules.descending)
        XCTAssertEqual(try rules.group() as NSDictionary, row["rule_group"] as? NSDictionary)
        XCTAssertFalse(AccountRule(.truePeak, "between", "-2", "").valid)
        XCTAssertFalse(AccountRule(.truePeak, "at_most", "13").valid)
        XCTAssertFalse(AccountRule(.audioHealth, "unknown").valid)
    }

    func testOnlyUnrestrictedServerSelectionsWidenSimilarityScope() async throws {
        let access = #"{"id":"listener","role":"user","library_mode":"own","adds_need_approval":false}"#
        let strict = access.replacingOccurrences(of: "false", with: "true")
        let reply = #"{"tracks":[{"track_id":"d","playable":false},{"track_id":"x","place":"yours","playable":true}]}"#
        let api = try await fixture(providers, challenge, token, access, reply, reply, strict, reply).link(name: "Phone") { _ in }
        _ = try await api.refreshAccess()
        let results = try await api.soundMatches("s", place: .server)
        XCTAssertEqual(results.map { $0.track.id }, ["x"])
        _ = try await api.soundMatches("s")
        _ = try await api.refreshAccess()
        _ = try await api.soundMatches("s", place: .server)
        let queries = calls.filter { $0.url?.path.hasSuffix("/similar") == true }.map { $0.url?.query?.contains("view=server") }
        XCTAssertEqual(queries, [true, false, false])
    }
}
