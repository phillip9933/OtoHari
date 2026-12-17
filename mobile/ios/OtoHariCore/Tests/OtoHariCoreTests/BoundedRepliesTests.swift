import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

private final class ChunkProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let url = request.url!
        if url.lastPathComponent == "stall" { return }
        let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil,
                                       headerFields: url.lastPathComponent == "large" ? ["Content-Length": "9999999"] : nil)!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        for _ in 0..<32 { client?.urlProtocol(self, didLoad: Data(repeating: 42, count: 65536)) }
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}

final class BoundedRepliesTests: XCTestCase {
    func testLimitIsInclusiveAndEnforcedOnHeadersAndChunks() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [ChunkProtocol.self]
        let replies = BoundedReplies()
        let session = URLSession(configuration: config, delegate: replies, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let bytes = 2 << 20
        func request(_ path: String) -> URLRequest { URLRequest(url: URL(string: "https://dn.example/" + path)!) }
        let (data, _) = try await replies.fetch(request("exact"), in: session, limit: bytes)
        XCTAssertEqual(data.count, bytes)
        for path in ["large", "chunked"] {
            do {
                _ = try await replies.fetch(request(path), in: session, limit: bytes - 1)
                XCTFail("Expected overflow on " + path)
            } catch DNError.invalidResponse {}
        }
        let stalled = request("stall")
        let cancelled = Task { try await replies.fetch(stalled, in: session, limit: bytes) }
        cancelled.cancel()
        do { _ = try await cancelled.value; XCTFail("Expected cancellation") }
        catch let error as URLError { XCTAssertEqual(error.code, .cancelled) }
    }
}
