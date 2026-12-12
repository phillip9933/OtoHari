import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

final class ReadReply: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let url = request.url!
        precondition(url.host == "fixture.invalid")
        if url.path.hasPrefix("/json/") {
            let overflow = url.lastPathComponent == "overflow"
            let empty = url.lastPathComponent == "empty"
            let response = HTTPURLResponse(url: url, statusCode: empty ? 204 : 201, httpVersion: nil,
                                           headerFields: ["Content-Type": "application/json"])!
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            if !empty {
                client?.urlProtocol(self, didLoad: overflow
                    ? Data(repeating: 0, count: DNReadKind.json.limit + 1)
                    : Data(#"{"created":true}"#.utf8))
            }
            client?.urlProtocolDidFinishLoading(self)
            return
        }
        if url.path.hasPrefix("/auth/") {
            let overflow = url.lastPathComponent == "overflow"
            let pending = url.lastPathComponent == "pending"
            let body = overflow
                ? Data(repeating: 0, count: DNReadKind.auth.limit + 1)
                : Data((pending ? "{\"error\":\"authorization_pending\"}" : "{\"token_type\":\"Bearer\"}").utf8)
            let response = HTTPURLResponse(url: url, statusCode: pending ? 400 : 200, httpVersion: nil,
                                           headerFields: ["Content-Type": pending ? "application/problem+json" : "application/json"])!
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: body)
            client?.urlProtocolDidFinishLoading(self)
            return
        }
        let status = url.lastPathComponent == "ignored-range" ? 200 : 206
        let response = HTTPURLResponse(url: url, statusCode: status, httpVersion: nil,
                                       headerFields: ["Content-Type": "audio/flac"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        if url.lastPathComponent == "overflow" {
            let chunk = Data(repeating: 0, count: DNReadKind.preview.limit / 2)
            client?.urlProtocol(self, didLoad: chunk)
            client?.urlProtocol(self, didLoad: chunk)
            client?.urlProtocol(self, didLoad: Data([1]))
        } else {
            client?.urlProtocol(self, didLoad: Data([0, 1]))
            client?.urlProtocol(self, didLoad: Data([2, 3]))
        }
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}

func boundedRead(_ name: String, kind: DNReadKind) -> DNReadTransfer.Reply? {
    let done = DispatchSemaphore(value: 0)
    var reply: DNReadTransfer.Reply?
    let transfer = DNReadTransfer(kind: kind) { result in
        reply = result
        done.signal()
    }
    let config = URLSessionConfiguration.ephemeral
    config.protocolClasses = [ReadReply.self]
    let session = URLSession(configuration: config, delegate: transfer, delegateQueue: nil)
    session.dataTask(with: URL(string: "https://fixture.invalid/" + name)!).resume()
    session.finishTasksAndInvalidate()
    precondition(done.wait(timeout: .now() + 5) == .success)
    return reply
}

precondition(boundedRead("ignored-range", kind: .preview) == nil, "A full response cannot supply a range preview")
precondition(boundedRead("overflow", kind: .preview) == nil, "Chunked audio exceeded the preview budget")
let accepted = boundedRead("bounded", kind: .preview)
precondition(accepted?.0 == 206 && accepted?.1 == "audio/flac" && accepted?.2 == Data([0, 1, 2, 3]).base64EncodedString())
print("Bounded iPhone reads reject incorrect preview responses and chunked overflow, and preserve valid audio bytes.")
let granted = boundedRead("auth/granted", kind: .auth)
precondition(granted?.0 == 200 && granted?.2 == #"{"token_type":"Bearer"}"#)
let pending = boundedRead("auth/pending", kind: .auth)
precondition(pending?.0 == 400 && pending?.1 == "application/problem+json"
             && pending?.2 == #"{"error":"authorization_pending"}"#)
precondition(boundedRead("auth/overflow", kind: .auth) == nil, "Chunked auth exceeded the response budget")
print("Bounded iPhone reads preserve App Connect JSON and reject oversized sign-in responses.")

let created = boundedRead("json/created", kind: .json)
precondition(created?.0 == 201 && created?.2 == #"{"created":true}"#)
precondition(boundedRead("json/empty", kind: .json)?.0 == 204)
precondition(boundedRead("json/overflow", kind: .json) == nil)
precondition(boundedRead("ignored-range", kind: .providerPreview)?.0 == 200)
precondition(boundedRead("overflow", kind: .providerPreview) == nil)
print("Bounded iPhone reads handle JSON mutations and complete provider audio within their budgets.")

func companionRead(budget: Int) async -> Data? {
    let config = URLSessionConfiguration.ephemeral
    config.protocolClasses = [ReadReply.self]
    let request = URLRequest(url: URL(string: "https://fixture.invalid/bounded")!)
    return await DNReadTransfer.companion(request, configuration: config, kind: .preview,
                                           budget: budget, allowed: { true })?.data
}
let exactBudget = await companionRead(budget: 4)
let overBudget = await companionRead(budget: 3)
precondition(exactBudget == Data([0, 1, 2, 3]) && overBudget == nil)
