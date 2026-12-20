import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariPlayback

private final class RangeFixture: URLProtocol {
    private static let lock = NSLock()
    private static var rateLimitRemaining = 0

    static func setRateLimitOnce(_ count: Int) {
        lock.lock()
        rateLimitRemaining = count
        lock.unlock()
    }

    private static func consumeRateLimit() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard rateLimitRemaining > 0 else { return false }
        rateLimitRemaining -= 1
        return true
    }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        let url = request.url!
        if url.lastPathComponent == "pending" { return } // Wait for cancellation.
        if url.lastPathComponent == "lost" {
            client?.urlProtocol(self, didFailWithError: URLError(.networkConnectionLost))
            return
        }
        if url.lastPathComponent == "ratelimited", Self.consumeRateLimit() {
            let response = HTTPURLResponse(url: url, statusCode: 429, httpVersion: "HTTP/1.1",
                                           headerFields: ["Retry-After": "0.25"])!
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            client?.urlProtocolDidFinishLoading(self)
            return
        }
        let range = request.value(forHTTPHeaderField: "Range")
        let tag = request.value(forHTTPHeaderField: "If-Match")
        var headers = ["Content-Type": "application/flac", "ETag": "\"song\""]
        var status = 206
        var bytes = ""
        XCTAssertEqual(request.value(forHTTPHeaderField: "Accept-Encoding"), "identity")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer fixture")
        if range == nil {
            status = 200
            headers = ["Content-Type": "audio/mpeg", "Accept-Ranges": "none"]
            bytes = "0123456789"
            switch url.lastPathComponent {
            case "direct": headers["Accept-Ranges"] = "bytes"; headers["Content-Length"] = "10"
            case "conflict": status = 409
            case "broken": headers["Content-Length"] = "14"
            case "html": headers["Content-Type"] = "text/html"
            default: break
            }
        } else {
            switch range {
            case "bytes=0-1":
                bytes = "01"
                headers["Content-Range"] = "bytes 0-1/10"
            case "bytes=2-", "bytes=2-8":
                bytes = "234"
                headers["Content-Range"] = "bytes 2-4/10"
                if url.lastPathComponent == "untagged" { headers.removeValue(forKey: "ETag") }
                if url.lastPathComponent == "truncated" { bytes = "23" }
            case "bytes=5-9", "bytes=5-8":
                XCTAssertEqual(tag, "\"song\"")
                bytes = "56789"
                headers["Content-Range"] = "bytes 5-9/10"
                if url.lastPathComponent == "swapped" { headers["ETag"] = "\"changed\"" }
                if url.lastPathComponent == "resized" { headers["Content-Range"] = "bytes 5-9/15" }
            case "bytes=7-":
                XCTAssertEqual(tag, "\"song\"")
                bytes = "789"
                headers["Content-Range"] = "bytes 7-9/10"
            default:
                XCTFail("Unexpected seek range: \(range ?? "nil")")
                status = 416
            }
            if url.lastPathComponent != "truncated" { headers["Content-Length"] = String(bytes.count) }
        }
        let response = HTTPURLResponse(url: url, statusCode: status, httpVersion: "HTTP/1.1", headerFields: headers)!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(bytes.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}

private final class RangeSink: StreamSink {
    let window: StreamWindow?
    let done = XCTestExpectation(description: "decoder read")
    let finished = DispatchSemaphore(value: 0)
    var isCancelled = false
    var bytes = Data()
    var length: Int64?
    var mime: String?
    var error: Error?

    init(_ window: StreamWindow?) {
        self.window = window
        done.assertForOverFulfill = true
    }

    func describe(mime: String, length: Int64, seekable: Bool) {
        XCTAssertNil(self.length)
        XCTAssertTrue(seekable)
        self.mime = mime
        self.length = length
    }

    func receive(_ data: Data) { bytes.append(data) }
    func finish(_ error: Error?) {
        self.error = error
        done.fulfill()
        finished.signal()
    }
}

final class StreamReaderTests: XCTestCase {
    private func request(_ path: String) -> URLRequest {
        var request = URLRequest(url: URL(string: "https://music.invalid/dn/api/v3/stream/local/" + path)!)
        request.setValue("Bearer fixture", forHTTPHeaderField: "Authorization")
        return request
    }

    private var configuration: URLSessionConfiguration {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [RangeFixture.self]
        return configuration
    }

    func testSeekBoundariesAndInvalidHeaders() {
        XCTAssertNil(StreamWindow(requested: -1, current: 0, length: 4, throughEnd: false))
        XCTAssertNil(StreamWindow(requested: 1, current: 10, length: 9, throughEnd: false))
        XCTAssertNil(StreamWindow(requested: .max, current: 0, length: 3, throughEnd: false))
        XCTAssertNil(StreamRange(status: 206, header: "bytes +2-4/10", offset: 2, length: 3, coding: nil))
        XCTAssertTrue(StreamRange.audio("Application/FLAC"))
        XCTAssertFalse(StreamRange.audio("text/html"))
    }

    @MainActor func testRangeCanFinishWhileMainThreadIsBusy() {
        let reader = StreamReader(capture: nil, configuration: configuration)
        defer { reader.close() }
        let sink = RangeSink(StreamWindow(requested: 2, current: 0, length: 0, throughEnd: true))
        reader.start(sink, request: request("song"))
        // Deliberately do not pump the main run loop or yield the main actor.
        guard sink.finished.wait(timeout: .now() + 3) == .success else {
            return XCTFail("Audio delivery waited for the main thread")
        }
        XCTAssertNil(sink.error)
        XCTAssertEqual(sink.bytes, Data("23456789".utf8))
    }

    @MainActor func testReadSubmittedAfterCloseDoesNotReopenStream() async {
        let reader = StreamReader(capture: nil, configuration: configuration)
        reader.close()
        let sink = RangeSink(nil)
        reader.start(sink, request: request("song"))
        await fulfillment(of: [sink.done], timeout: 3)
        XCTAssertEqual((sink.error as? URLError)?.code, .cancelled)
        XCTAssertNil(sink.mime)
    }

    @MainActor func testMetadataAndLaterSeekShareIdentity() async throws {
        let reader = StreamReader(capture: nil, configuration: configuration)
        defer { reader.close() }
        let info = RangeSink(nil)
        reader.start(info, request: request("song"))
        await fulfillment(of: [info.done], timeout: 3)
        XCTAssertNil(info.error)
        XCTAssertTrue(info.bytes.isEmpty)
        XCTAssertEqual(info.mime, "application/flac")
        XCTAssertEqual(info.length, 10)
        let tail = RangeSink(StreamWindow(requested: 7, current: 0, length: 0, throughEnd: true))
        reader.start(tail, request: request("song"))
        await fulfillment(of: [tail.done], timeout: 3)
        XCTAssertNil(tail.error)
        XCTAssertEqual(tail.bytes, Data("789".utf8))
    }

    @MainActor func testFadeTailScanAndCancellationLeavePlaybackContiguous() async {
        let reader = StreamReader(capture: nil, configuration: configuration)
        defer { reader.close() }
        // Playback has already established the file identity before the fade scan.
        let metadata = RangeSink(nil)
        reader.start(metadata, request: request("song"))
        await fulfillment(of: [metadata.done], timeout: 3)
        XCTAssertNil(metadata.error)
        let live = RangeSink(StreamWindow(requested: 2, current: 2, length: 0, throughEnd: true))
        let scan = RangeSink(StreamWindow(requested: 7, current: 7, length: 0, throughEnd: true))
        let abandoned = RangeSink(StreamWindow(requested: 7, current: 7, length: 0, throughEnd: true))
        reader.start(live, request: request("song"))
        reader.start(abandoned, request: request("pending"))
        reader.start(scan, request: request("song"))
        reader.cancel(abandoned)
        await fulfillment(of: [live.done, scan.done], timeout: 3)
        XCTAssertNil(live.error)
        XCTAssertNil(scan.error)
        XCTAssertEqual(live.bytes, Data("23456789".utf8))
        XCTAssertEqual(scan.bytes, Data("789".utf8))
        XCTAssertTrue(abandoned.bytes.isEmpty)
    }

    @MainActor func testCappedResponseContinuesAtFirstMissingByte() async {
        let reader = StreamReader(capture: nil, configuration: configuration)
        defer { reader.close() }
        let bounded = RangeSink(StreamWindow(requested: 0, current: 2, length: 9, throughEnd: false))
        let open = RangeSink(StreamWindow(requested: 2, current: 0, length: 0, throughEnd: true))
        reader.start(bounded, request: request("song"))
        reader.start(open, request: request("song"))
        await fulfillment(of: [bounded.done, open.done], timeout: 3)
        XCTAssertNil(bounded.error)
        XCTAssertNil(open.error)
        XCTAssertEqual(bounded.bytes, Data("2345678".utf8))
        XCTAssertEqual(open.bytes, Data("23456789".utf8))
    }

    @MainActor func testNoJoiningUnknownChangedOrIncompleteRepresentations() async {
        for scenario in ["untagged", "swapped", "resized", "truncated"] {
            let reader = StreamReader(capture: nil, configuration: configuration)
            defer { reader.close() }
            let sink = RangeSink(StreamWindow(requested: 2, current: 0, length: 0, throughEnd: true))
            reader.start(sink, request: request(scenario))
            await fulfillment(of: [sink.done], timeout: 3)
            XCTAssertNotNil(sink.error, scenario)
            XCTAssertEqual(sink.bytes, Data((scenario == "truncated" ? "23" : "234").utf8), scenario)
        }
    }

    @MainActor func testRateLimitedRangeRetriesAndCompletes() async {
        RangeFixture.setRateLimitOnce(1)
        let reader = StreamReader(capture: nil, configuration: configuration)
        defer { reader.close() }
        let sink = RangeSink(StreamWindow(requested: 0, current: 0, length: 2, throughEnd: false))
        reader.start(sink, request: request("ratelimited"))
        await fulfillment(of: [sink.done], timeout: 3)
        XCTAssertNil(sink.error)
        XCTAssertEqual(sink.bytes, Data("01".utf8))
    }

    @MainActor func testCloseCancelsPendingSeekOnce() async {
        let reader = StreamReader(capture: nil, configuration: configuration)
        let sink = RangeSink(StreamWindow(requested: 2, current: 0, length: 0, throughEnd: true))
        reader.start(sink, request: request("pending"))
        reader.close()
        await fulfillment(of: [sink.done], timeout: 3)
        XCTAssertEqual((sink.error as? URLError)?.code, .cancelled)
        XCTAssertTrue(sink.bytes.isEmpty)
    }

    func testChunkedConversionSupportsConcurrentReadsAndBackwardSeek() async {
        let staged = expectation(description: "converted track")
        let song = ConvertedTrack(original: request("original").url!, converted: request("converted"), capture: nil,
                                  configuration: configuration, staged: { XCTAssertTrue($0); staged.fulfill() },
                                  direct: { _, _ in XCTFail("Unexpected fallback") })
        defer { song.close() }
        let tail = RangeSink(StreamWindow(requested: 6, current: 7, length: 0, throughEnd: true))
        let info = RangeSink(nil)
        song.request(tail)
        song.request(info)
        await fulfillment(of: [staged, tail.done, info.done], timeout: 3)
        XCTAssertNil(tail.error)
        XCTAssertEqual(tail.bytes, Data("789".utf8))
        XCTAssertEqual(info.length, 10)
        XCTAssertEqual(info.mime, "audio/mpeg")
        let head = RangeSink(StreamWindow(requested: 1, current: 0, length: 4, throughEnd: false))
        song.request(head)
        await fulfillment(of: [head.done], timeout: 3)
        XCTAssertNil(head.error)
        XCTAssertEqual(head.bytes, Data("1234".utf8))
    }

    @MainActor func testLoaderPreservesNetworkFailuresAndRejectsMismatchedBodies() async {
        for scenario in ["lost", "truncated", "swapped", "untagged"] {
            let reader = StreamReader(capture: nil, configuration: configuration)
            defer { reader.close() }
            let sink = RangeSink(StreamWindow(requested: 2, current: 0, length: 0, throughEnd: true))
            reader.start(sink, request: request(scenario))
            await fulfillment(of: [sink.done], timeout: 3)
            XCTAssertNotNil(sink.error)
            XCTAssertEqual(reader.failure.retryable, scenario == "lost" || scenario == "truncated", scenario)
        }
    }

    func testConversionRejectsHTMLAndShortBody() async {
        for scenario in ["html", "broken", "lost"] {
            let song = ConvertedTrack(original: request("original").url!, converted: request(scenario), capture: nil,
                                      configuration: configuration, staged: { _ in XCTFail("Unexpected stage") },
                                      direct: { _, _ in XCTFail("Unexpected fallback") })
            defer { song.close() }
            let sink = RangeSink(StreamWindow(requested: 2, current: 0, length: 0, throughEnd: true))
            song.request(sink)
            await fulfillment(of: [sink.done], timeout: 3)
            XCTAssertNotNil(sink.error, scenario)
            XCTAssertTrue(sink.bytes.isEmpty)
            XCTAssertEqual(song.failure.retryable, scenario != "html", scenario)
        }
    }

    func testConversionFallsBackToTheCorrectRequest() async {
        for scenario in ["conflict", "direct"] {
            let original = request("original").url!
            let conversion = request(scenario)
            let sink = RangeSink(nil)
            let song = ConvertedTrack(original: original, converted: conversion, capture: nil,
                                      configuration: configuration, staged: { _ in XCTFail("Unexpected stage") }) { url, read in
                XCTAssertEqual(url, scenario == "conflict" ? original : conversion.url)
                XCTAssertTrue(read === sink)
                read.finish(nil)
            }
            defer { song.close() }
            song.request(sink)
            await fulfillment(of: [sink.done], timeout: 3)
            XCTAssertNil(sink.error)
        }
    }
}
