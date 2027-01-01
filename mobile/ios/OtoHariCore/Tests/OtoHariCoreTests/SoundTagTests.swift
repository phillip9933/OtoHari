import XCTest
import Foundation
@testable import OtoHariCore

final class SoundTagTests: ClientFixture {
    private let playlist = """
    {"id":"s","name":"Sound","revision":1,"sort":"title","order":"asc",
     "rule_group":{"match":"all","rules":[],"groups":[{"match":"any","rules":[
     {"field":"sound_tag","op":"is","value":"ambient"},{"field":"sound_tag","op":"is_not","value":"female_vocals"}]}]}}
    """

    func testCuratedTagsMatchTheDNMaskAndUseStringValues() throws {
        let slugs = "mellow chill ambient sad happy party dance experimental acoustic instrumental guitar electronic female_vocals male_vocals"
        XCTAssertEqual(slugs.components(separatedBy: " "), SoundTag.allCases.map(\.rawValue))
        let field = RuleField.soundTag
        XCTAssertEqual(field.operators, ["is", "is_not"])
        XCTAssertTrue(field.rule().valid)
        for tag in SoundTag.allCases {
            for op in field.operators {
                let leaf = ["field": "sound_tag", "op": op, "value": tag.rawValue]
                let row: Row = ["sort": "title", "order": "asc", "rule_group": ["match": "all", "rules": [leaf]] as Row]
                let rules = try AccountRules(row: row)
                XCTAssertEqual(rules.rules, [AccountRule(field, op, tag.rawValue)])
                XCTAssertEqual(try rules.group()["rules"] as? [[String: String]], [leaf])
            }
        }
        for value in ["", " Mellow", "mellow ", "ambient,party", "future", "female vocals"] {
            XCTAssertFalse(AccountRule(field, "is", value).valid)
        }
        let rules = AccountRules(rules: [field.rule()])
        for page in [Destination.artists, .albums] {
            XCTAssertFalse(field.available(page, extendedRules: true, soundTags: true))
            XCTAssertThrowsError(try rules.browseQuery(page))
        }
    }

    func testTracksPreviewAndPlaylistSaveKeepNestedTagsIntact() async throws {
        let empty = #"{"items":[]}"#
        let session = try await fixture(providers, challenge, token, "[\(playlist)]", empty, empty, playlist).link(name: "Phone") { _ in }
        let lists = try await session.accountLists()
        let original = try XCTUnwrap(lists?.first)
        XCTAssertTrue(original.editable)
        let rules = try XCTUnwrap(original.definition)
        XCTAssertTrue(rules.usesSoundTags)
        XCTAssertEqual(rules.allRules.last?.label(), "Sound tag is not Female vocals")
        let source = BrowseSource(.tracks, account: rules)
        XCTAssertNil(source.devicePlaylist)
        XCTAssertFalse(source.canSaveSection)
        XCTAssertEqual(source.accountPlaylist, rules)
        _ = try await source.load(session, layout: HomeLayout())
        _ = try await session.previewAccount(rules)
        let saved = try await session.saveAccountList("Sound", rules: rules, original: original, createKey: UUID())
        XCTAssertEqual(saved.definition, rules)
        let row = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(playlist.utf8)) as? Row)
        let expected = try XCTUnwrap(row["rule_group"] as? NSDictionary)
        for call in calls[4...5] {
            let query = URLComponents(url: try XCTUnwrap(call.url), resolvingAgainstBaseURL: false)?.queryItems
            let group = try XCTUnwrap(query?.first { $0.name == "rule_group" }?.value)
            XCTAssertEqual(try JSONSerialization.jsonObject(with: Data(group.utf8)) as? NSDictionary, expected)
        }
        XCTAssertEqual(calls.last?.httpMethod, "PUT")
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row)
        XCTAssertEqual(body["rule_group"] as? NSDictionary, expected)
    }

    func testUnknownTagOrFutureParametersStayReadOnly() async throws {
        let future = [playlist.replacingOccurrences(of: "ambient", with: "future"),
                      playlist.replacingOccurrences(of: "is_not", with: "similar"),
                      playlist.replacingOccurrences(of: "\"ambient\"", with: "\"ambient\",\"score\":1")]
        for row in future {
            calls.removeAll()
            let session = try await fixture(providers, challenge, token, "[\(row)]").link(name: "Phone") { _ in }
            let lists = try await session.accountLists()
            let original = try XCTUnwrap(lists?.first)
            XCTAssertFalse(original.editable)
            XCTAssertNil(original.definition)
            do {
                _ = try await session.saveAccountList("Changed", rules: AccountRules(), original: original, createKey: UUID())
                XCTFail()
            } catch is PlaylistChanged {}
            XCTAssertEqual(calls.count, 4)
        }
    }

    func testOlderDisabledAndOfflineServersKeepLegacyFilters() async throws {
        let session = try await fixture(providers, challenge, token, "missing", #"{"enabled":false}"#,
                                        #"{"enabled":true}"#).link(name: "Phone") { _ in }
        for expected in [false, false, true, false] {
            let enabled = (try? await session.soundStatus().enabled) ?? false
            XCTAssertEqual(expected, enabled)
            for page in [nil, Destination.tracks, .favorites] {
                XCTAssertEqual(expected, RuleField.soundTag.available(page, extendedRules: true, soundTags: enabled))
                XCTAssertTrue(RuleField.genre.available(page, extendedRules: false, soundTags: enabled))
            }
            if enabled { session.policy.offlineOnly = true }
        }
        XCTAssertEqual(calls.count, 6)
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.url?.path.hasSuffix("/sound/status") == true })
    }
}
