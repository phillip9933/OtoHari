import XCTest
@testable import OtoHariCore

final class PairingCheckTests: ClientFixture {
    func testMixedRegistrationsAreReadOnly() async throws {
        let check = try await fixture(providers, #"{"device_authorization":false}"#).codeSignInCheck()
        XCTAssertEqual(check.phone, true)
        XCTAssertEqual(check.tv, false)
        XCTAssertTrue(check.guidance(television: true).contains("otohari-tv"))
        XCTAssertEqual(calls.compactMap { $0.url?.query }, ["client_id=otohari", "client_id=otohari-tv"])
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" && $0.url?.path == "/dn/api/v3/auth/providers" &&
            $0.value(forHTTPHeaderField: "Authorization") == nil && $0.httpBody == nil })
    }

    func testAdviceFollowsTheDeviceCheckingItsOwnRegistration() {
        for other: Bool? in [false, nil, true] {
            let phoneReady = CodeSignInCheck(phone: true, tv: other)
            let tvReady = CodeSignInCheck(phone: other, tv: true)
            XCTAssertTrue(phoneReady.guidance(television: false).contains("Continue"))
            XCTAssertTrue(tvReady.guidance(television: true).contains("Continue"))
            if other != true {
                XCTAssertTrue(phoneReady.guidance(television: true).contains("otohari-tv"))
                XCTAssertTrue(tvReady.guidance(television: false).contains("otohari "))
            }
        }
    }

    func testAbsentFlagsAreNotFalse() async throws {
        let check = try await fixture("{}", "{}").codeSignInCheck()
        XCTAssertNil(check.phone)
        XCTAssertNil(check.tv)
        XCTAssertTrue(CodeSignInCheck(phone: false, tv: false).guidance(television: false).contains("HTTPS"))
    }

    func testInvalidOrBlockedDiscoveryCannotAppearDisabled() async throws {
        for doc in ["guest-forbidden", "throttle", #"{"device_authorization":"true"}"#, #"{"device_authorization":null}"#] {
            calls.removeAll()
            let client = try fixture(doc)
            do {
                _ = try await client.codeSignInCheck()
                XCTFail("Malformed or blocked result")
            } catch { XCTAssertEqual(calls.count, 1) }
        }
    }

    func testClosingBeforeDiscoverySkipsRequests() async throws {
        let client = try fixture(providers, providers)
        let task = Task {
            withUnsafeCurrentTask { $0?.cancel() }
            return try await client.codeSignInCheck()
        }
        do { _ = try await task.value; XCTFail("Expected cancellation") }
        catch is CancellationError { XCTAssertTrue(calls.isEmpty) }
    }
}
