import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariPlayback

private final class RangeFixture: URLProtocol {
    // One second of stereo silence, 16-bit / 44.1 kHz, encoded with FLAC
    // without padding or a seek table. No network or external decoder needed.
    static let flac = Data(base64Encoded: """
        ZkxhQwAAACIQABAAAAAOAAAQCsRC8AAArETSsSAZkBm2OdWn4rNGPpyXhAAAKCAAAAByZWZlcmVu
        Y2UgbGliRkxBQyAxLjUuMCAyMDI1MDIxMQAAAAD/+MkYAMIAAAAAAAC47v/4yRgBxQAAAAAAAC+b
        //jJGALMAAAAAAAAFgH/+MkYA8sAAAAAAACBdP/4yRgE3gAAAAAAAGU1//jJGAXZAAAAAAAA8kD/
        +MkYBtAAAAAAAADL2v/4yRgH1wAAAAAAAFyv//jJGAj6AAAAAAAAg13/+MkYCf0AAAAAAAAUKP/4
        eRgKDEOzAAAAAAAA4sk=
        """, options: .ignoreUnknownCharacters)!

    private static let lock = NSLock()
    private static var rateLimitRemaining = 0
    private static var stoppedFills = 0
    static var stopCount: Int { lock.withLock { stoppedFills } }
    private static var headerProbes = 0
    static var probeCount: Int { lock.withLock { headerProbes } }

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
    override func stopLoading() {
        if request.url?.lastPathComponent == "wave-header-stop", request.value(forHTTPHeaderField: "Range") == "bytes=2-" {
            Self.lock.withLock { Self.stoppedFills += 1 }
        }
    }

    override func startLoading() {
        let url = request.url!
        if url.lastPathComponent.hasPrefix("wave-header") {
            Self.lock.withLock { Self.headerProbes += 1 }
        }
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
            case "original-flac":
                let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: "HTTP/1.1",
                    headerFields: ["Content-Type": "audio/flac", "Accept-Ranges": "bytes",
                                   "Content-Length": String(Self.flac.count)])!
                client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
                client?.urlProtocol(self, didLoad: Self.flac)
                client?.urlProtocolDidFinishLoading(self)
                return
            case "bad-flac", "large-flac":
                bytes = "not-a-flac"
                headers = ["Content-Type": "audio/flac", "Accept-Ranges": "bytes",
                           "Content-Length": url.lastPathComponent == "large-flac" ? "1073741824" : "10"]
            case "direct": headers["Accept-Ranges"] = "bytes"; headers["Content-Length"] = "10"
            case "conflict": status = 409
            case "broken": headers["Content-Length"] = "14"
            case "html": headers["Content-Type"] = "text/html"
            default: break
            }
        } else if url.lastPathComponent == "forbidden" {
            status = 403
            headers = ["Content-Type": "text/plain"]
            bytes = "private response text"
        } else {
            if url.lastPathComponent == "wave-header-weak" { headers["ETag"] = "W/\"song\"" }
            if ["wave-header-stalled", "wave-header-stop"].contains(url.lastPathComponent), range == "bytes=2-" { return }
            if url.lastPathComponent.hasPrefix("wave-header-dn") {
                headers.removeValue(forKey: "ETag")
                if range == "bytes=0-" && url.lastPathComponent == "wave-header-dn-capped" {
                    headers["Content-Range"] = "bytes 0-4/10"
                    headers["Content-Length"] = "5"
                    let response = HTTPURLResponse(url: url, statusCode: 206, httpVersion: "HTTP/1.1", headerFields: headers)!
                    client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
                    client?.urlProtocol(self, didLoad: Data("XXXXX".utf8))
                    client?.urlProtocolDidFinishLoading(self)
                    return
                }
            }
            if url.lastPathComponent == "wave-header-song" {
                let start = Int(range!.dropFirst(6).split(separator: "-").first!)!
                let total = 786432
                let end = range == "bytes=0-1" ? 2 : total
                if start > 0 { XCTAssertEqual(tag, "\"song\"") }
                headers["Content-Range"] = "bytes \(start)-\(end-1)/\(total)"
                headers["Content-Length"] = String(end - start)
                let response = HTTPURLResponse(url: url, statusCode: 206, httpVersion: "HTTP/1.1", headerFields: headers)!
                client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
                client?.urlProtocol(self, didLoad: Data(repeating: 37, count: end - start))
                client?.urlProtocolDidFinishLoading(self)
                return
            }
            switch range {
            case "bytes=0-":
                bytes = "0123456789"
                headers["Content-Range"] = "bytes 0-9/10"
            case "bytes=0-1":
                bytes = "01"
                headers["Content-Range"] = "bytes 0-1/10"
            case "bytes=2-", "bytes=2-8":
                bytes = "234"
                headers["Content-Range"] = "bytes 2-4/10"
                if url.lastPathComponent == "untagged" { headers.removeValue(forKey: "ETag") }
                if url.lastPathComponent == "truncated" { bytes = "23" }
            case "bytes=5-9", "bytes=5-8":
                if url.lastPathComponent.hasPrefix("date-") {
                    XCTAssertEqual(request.value(forHTTPHeaderField: "If-Range"), "Tue, 01 Jan 2019 00:00:00 GMT")
                } else { XCTAssertEqual(tag, "\"song\"") }
                bytes = "56789"
                headers["Content-Range"] = "bytes 5-9/10"
                if url.lastPathComponent == "swapped" { headers["ETag"] = "\"changed\"" }
                if url.lastPathComponent == "resized" { headers["Content-Range"] = "bytes 5-9/15" }
            case "bytes=7-":
                if !url.lastPathComponent.hasPrefix("wave-header-dn") { XCTAssertEqual(tag, "\"song\"") }
                bytes = "789"
                headers["Content-Range"] = "bytes 7-9/10"
            default:
                XCTFail("Unexpected seek range: \(range ?? "nil")")
                status = 416
            }
            if url.lastPathComponent.hasPrefix("date-") {
                headers.removeValue(forKey: "ETag")
                headers["Date"] = "Thu, 03 Jan 2019 00:00:00 GMT"
                headers["Last-Modified"] = "Tue, 01 Jan 2019 00:00:00 GMT"
                if range == "bytes=5-9" {
                    if url.lastPathComponent == "date-changed" { headers["Last-Modified"] = "Wed, 02 Jan 2019 00:00:00 GMT" }
                    if url.lastPathComponent == "date-lost" { headers.removeValue(forKey: "Last-Modified") }
                }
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

    @MainActor func testWaveformHeaderReusesValidatedBytesOnlyWithinTheSameStream() async {
        let reader = StreamReader(capture: nil, configuration: configuration)
        let before = RangeFixture.probeCount
        let query = request("wave-header")
        let head = StreamWindow(requested: 0, current: 0, length: 2, throughEnd: false)
        let playback = RangeSink(head)
        reader.start(playback, request: query)
        await fulfillment(of: [playback.done], timeout: 3)
        XCTAssertNil(playback.error)
        let metadata = RangeSink(nil)
        let waveform = RangeSink(head)
        reader.start(metadata, request: query)
        reader.start(waveform, request: query)
        await fulfillment(of: [metadata.done, waveform.done], timeout: 3)
        XCTAssertEqual(metadata.length, 10)
        XCTAssertEqual(metadata.mime, "application/flac")
        XCTAssertTrue(metadata.bytes.isEmpty)
        XCTAssertEqual(waveform.bytes, Data("01".utf8))
        XCTAssertEqual(RangeFixture.probeCount - before, 1)
        let remaining = RangeSink(StreamWindow(requested: 2, current: 2, length: 0, throughEnd: true))
        reader.start(remaining, request: query)
        await fulfillment(of: [remaining.done], timeout: 3)
        XCTAssertEqual(remaining.bytes, Data("23456789".utf8))
        XCTAssertEqual(RangeFixture.probeCount - before, 3)
        var changed = query
        changed.setValue("different", forHTTPHeaderField: "X-Representation")
        for request in [changed, request("wave-header-other")] {
            let independent = RangeSink(head)
            reader.start(independent, request: request)
            await fulfillment(of: [independent.done], timeout: 3)
            XCTAssertNil(independent.error)
        }
        XCTAssertEqual(RangeFixture.probeCount - before, 5)
        reader.close()
        let closed = RangeSink(head)
        reader.start(closed, request: query)
        await fulfillment(of: [closed.done], timeout: 3)
        XCTAssertEqual((closed.error as? URLError)?.code, .cancelled)
        XCTAssertTrue(closed.bytes.isEmpty)
    }

    @MainActor func testPlaybackRestartFromZeroExpandsWaveformHeaderWithoutAnotherRead() async {
        let reader = StreamReader(capture: nil, configuration: configuration)
        defer { reader.close() }
        let before = RangeFixture.probeCount
        let query = request("wave-header-overlap")
        // The player probes two bytes, then starts an overlapping read at zero.
        let head = RangeSink(StreamWindow(requested: 0, current: 0, length: 2, throughEnd: false))
        reader.start(head, request: query)
        await fulfillment(of: [head.done], timeout: 3)
        XCTAssertEqual(head.bytes, Data("01".utf8))
        let playback = RangeSink(StreamWindow(requested: 0, current: 0, length: 0, throughEnd: true))
        reader.start(playback, request: query)
        await fulfillment(of: [playback.done], timeout: 3)
        XCTAssertEqual(playback.bytes, Data("0123456789".utf8))
        let afterPlayback = RangeFixture.probeCount
        XCTAssertEqual(afterPlayback - before, 2)
        let scan = RangeSink(StreamWindow(requested: 7, current: 7, length: 0, throughEnd: true))
        reader.start(scan, request: query)
        await fulfillment(of: [scan.done], timeout: 3)
        XCTAssertEqual(scan.bytes, Data("789".utf8))
        XCTAssertEqual(RangeFixture.probeCount, afterPlayback)
    }

    @MainActor func testPlayingSongFillsOnlyOnRequestAndSharesDiskWithWaveformAndSeek() async {
        let reader = StreamReader(capture: nil, configuration: configuration, stage: true)
        let query = request("wave-header-song")
        let before = RangeFixture.probeCount
        let head = RangeSink(StreamWindow(requested: 0, current: 0, length: 2, throughEnd: false))
        reader.start(head, request: query)
        await fulfillment(of: [head.done], timeout: 3)
        XCTAssertFalse(reader.stagedInFull)
        XCTAssertTrue(reader.canFill)
        XCTAssertEqual(RangeFixture.probeCount - before, 1)
        reader.readAhead(true)
        let waveform = RangeSink(StreamWindow(requested: 0, current: 0, length: 0, throughEnd: true))
        reader.start(waveform, request: query)
        await fulfillment(of: [waveform.done], timeout: 3)
        XCTAssertNil(waveform.error)
        XCTAssertEqual(waveform.bytes, Data(repeating: 37, count: 786432))
        XCTAssertTrue(reader.stagedInFull)
        XCTAssertFalse(reader.canFill)
        reader.readAhead(false)
        let seek = RangeSink(StreamWindow(requested: 540000, current: 540000, length: 183456, throughEnd: false))
        reader.start(seek, request: query)
        await fulfillment(of: [seek.done], timeout: 3)
        XCTAssertNil(seek.error)
        XCTAssertEqual(seek.bytes, Data(repeating: 37, count: 183456))
        XCTAssertEqual(RangeFixture.probeCount - before, 2)
        var other = query
        other.setValue("other", forHTTPHeaderField: "X-Representation")
        let different = RangeSink(seek.window)
        reader.start(different, request: other)
        await fulfillment(of: [different.done], timeout: 3)
        XCTAssertEqual(RangeFixture.probeCount - before, 3)
        reader.close()
        let closed = RangeSink(seek.window)
        reader.start(closed, request: query)
        await fulfillment(of: [closed.done], timeout: 3)
        XCTAssertEqual((closed.error as? URLError)?.code, .cancelled)
        XCTAssertFalse(reader.stagedInFull)
    }

    @MainActor func testUnreadableStagedBlockResumesTheSeekOnceFromItsOriginalOffset() async throws {
        let reader = StreamReader(capture: nil, configuration: configuration, stage: true)
        defer { reader.close() }
        let query = request("wave-header-song")
        let head = RangeSink(StreamWindow(requested: 0, current: 0, length: 2, throughEnd: false))
        reader.start(head, request: query)
        await fulfillment(of: [head.done], timeout: 3)
        reader.readAhead(true)
        for _ in 0..<100 where !reader.stagedInFull { try await Task.sleep(nanoseconds: 5_000_000) }
        let audio = try XCTUnwrap(reader.bufferedAudio)
        let handle = try FileHandle(forWritingTo: audio.url)
        try handle.truncate(atOffset: 0)
        try handle.close()
        let probes = RangeFixture.probeCount
        // Beyond the header held in memory, the short disk read must fall back to HTTP.
        let seek = RangeSink(StreamWindow(requested: 540000, current: 540000, length: 4096, throughEnd: false))
        reader.start(seek, request: query)
        await fulfillment(of: [seek.done], timeout: 3)
        XCTAssertNil(seek.error)
        XCTAssertEqual(seek.bytes, Data(repeating: 37, count: 4096))
        XCTAssertEqual(RangeFixture.probeCount, probes + 1)
        XCTAssertNil(reader.bufferedAudio)
        XCTAssertFalse(reader.canFill)
        XCTAssertNil(reader.failure.retryable)
    }

    @MainActor func testWaveformRetryCanHoldCompletedAudioAcrossReaderRetirement() async throws {
        let reader = StreamReader(capture: nil, configuration: configuration, stage: true)
        let query = request("wave-header-song")
        let before = RangeFixture.probeCount
        let first = RangeSink(StreamWindow(requested: 0, current: 0, length: 2, throughEnd: false))
        reader.start(first, request: query)
        await fulfillment(of: [first.done], timeout: 3)
        XCTAssertNil(reader.bufferedAudio)
        reader.readAhead(true)
        for _ in 0..<100 where !reader.stagedInFull { try await Task.sleep(nanoseconds: 5000000) }
        var held: CapturedAudio? = try XCTUnwrap(reader.bufferedAudio)
        let url = try XCTUnwrap(held?.url)
        reader.close()
        reader.worker.sync {}
        XCTAssertNil(reader.bufferedAudio)
        XCTAssertEqual(try Data(contentsOf: url), Data(repeating: 37, count: 786432))
        XCTAssertEqual(RangeFixture.probeCount - before, 2)
        held = nil
        XCTAssertFalse(FileManager.default.fileExists(atPath: url.path))
    }

    @MainActor func testSpeculativeReadFailureLeavesPlaybackAndFailureStateAlone() async {
        let reader = StreamReader(capture: nil, configuration: configuration, stage: true)
        defer { reader.close() }
        let query = request("swapped")
        let head = RangeSink(StreamWindow(requested: 0, current: 0, length: 2, throughEnd: false))
        reader.start(head, request: query)
        await fulfillment(of: [head.done], timeout: 3)
        reader.readAhead(true)
        let early = RangeSink(StreamWindow(requested: 0, current: 0, length: 5, throughEnd: false))
        reader.start(early, request: query)
        await fulfillment(of: [early.done], timeout: 3)
        XCTAssertEqual(early.bytes, Data("01234".utf8))
        for _ in 0..<100 {
            if !reader.canFill { break }
            try? await Task.sleep(nanoseconds: 5000000)
        }
        XCTAssertFalse(reader.canFill)
        XCTAssertFalse(reader.stagedInFull)
        XCTAssertNil(reader.failure.retryable)
    }

    @MainActor func testDecoderDoesNotWaitForStalledReadAheadOnUnchangedNetwork() async {
        let reader = StreamReader(capture: nil, configuration: configuration, stage: true)
        defer { reader.close() }
        let before = RangeFixture.probeCount
        let query = request("wave-header-stalled")
        let head = RangeSink(StreamWindow(requested: 0, current: 0, length: 2, throughEnd: false))
        reader.start(head, request: query)
        await fulfillment(of: [head.done], timeout: 3)
        reader.readAhead(true)
        for _ in 0..<100 {
            if RangeFixture.probeCount - before == 2 { break }
            try? await Task.sleep(nanoseconds: 5000000)
        }
        XCTAssertEqual(RangeFixture.probeCount - before, 2)
        // No route change or UI tick. The player needs the next byte and
        // the background connection stops responding after the probe.
        let play = RangeSink(StreamWindow(requested: 0, current: 0, length: 9, throughEnd: false))
        reader.start(play, request: query)
        await fulfillment(of: [play.done], timeout: 3)
        XCTAssertNil(play.error)
        XCTAssertEqual(play.bytes, Data("012345678".utf8))
        XCTAssertFalse(reader.canFill)
        XCTAssertNil(reader.failure.retryable)
        XCTAssertEqual(RangeFixture.probeCount - before, 4)
    }

    @MainActor func testCancelledDecoderDoesNotAbortReadAheadOrReopenItsRange() async {
        let reader = StreamReader(capture: nil, configuration: configuration, stage: true)
        defer { reader.close() }
        let before = RangeFixture.probeCount
        let query = request("wave-header-stalled")
        let head = RangeSink(StreamWindow(requested: 0, current: 0, length: 2, throughEnd: false))
        reader.start(head, request: query)
        await fulfillment(of: [head.done], timeout: 3)
        reader.readAhead(true)
        let decoder = RangeSink(StreamWindow(requested: 2, current: 2, length: 7, throughEnd: false))
        reader.start(decoder, request: query)
        reader.cancel(decoder)
        decoder.done.isInverted = true
        await fulfillment(of: [decoder.done], timeout: 1.1)
        XCTAssertTrue(reader.canFill)
        XCTAssertEqual(RangeFixture.probeCount - before, 2)
    }

    @MainActor func testStopAfterFinalSeekCancelsFillWithNoWaitingDecoderAndAllowsResume() async throws {
        let reader = StreamReader(capture: nil, configuration: configuration, stage: true)
        defer { reader.close() }
        let query = request("wave-header-stop")
        let probes = RangeFixture.probeCount
        let stops = RangeFixture.stopCount
        let head = RangeSink(StreamWindow(requested: 0, current: 0, length: 2, throughEnd: false))
        reader.start(head, request: query)
        await fulfillment(of: [head.done], timeout: 3)
        reader.readAhead(true)
        for _ in 0..<100 where RangeFixture.probeCount < probes + 2 { try await Task.sleep(nanoseconds: 5_000_000) }
        XCTAssertEqual(RangeFixture.probeCount, probes + 2)
        let tail = RangeSink(StreamWindow(requested: 7, current: 7, length: 0, throughEnd: true))
        reader.start(tail, request: query)
        await fulfillment(of: [tail.done], timeout: 3)
        XCTAssertEqual(tail.bytes, Data("789".utf8))
        // No pending decoder request or watchdog remains to stop this transfer.
        reader.readAhead(false)
        reader.readAhead(false)
        for _ in 0..<100 where RangeFixture.stopCount == stops { try await Task.sleep(nanoseconds: 5_000_000) }
        XCTAssertEqual(RangeFixture.stopCount, stops + 1)
        XCTAssertEqual(RangeFixture.probeCount, probes + 3)
        XCTAssertFalse(reader.stagedInFull)
        XCTAssertNil(reader.failure.retryable)
        reader.readAhead(true)
        for _ in 0..<100 where RangeFixture.probeCount < probes + 4 { try await Task.sleep(nanoseconds: 5_000_000) }
        XCTAssertEqual(RangeFixture.probeCount, probes + 4)
    }

    @MainActor func testStoppingReadAheadUnblocksSeekAndKeepsTheNextRangeIndependent() async {
        let reader = StreamReader(capture: nil, configuration: configuration, stage: true)
        defer { reader.close() }
        let before = RangeFixture.probeCount
        let query = request("wave-header-stalled")
        let head = RangeSink(StreamWindow(requested: 0, current: 0, length: 2, throughEnd: false))
        reader.start(head, request: query)
        await fulfillment(of: [head.done], timeout: 3)
        reader.readAhead(true)
        for _ in 0..<100 {
            if RangeFixture.probeCount - before == 2 { break }
            try? await Task.sleep(nanoseconds: 5000000)
        }
        XCTAssertEqual(RangeFixture.probeCount - before, 2)
        // A follower has the head and needs the rest. Switch away from
        // unmetered Wi-Fi and ensure only its explicit range continues.
        let follower = RangeSink(StreamWindow(requested: 0, current: 0, length: 9, throughEnd: false))
        reader.start(follower, request: query)
        reader.readAhead(false)
        await fulfillment(of: [follower.done], timeout: 3)
        XCTAssertNil(follower.error)
        XCTAssertEqual(follower.bytes, Data("012345678".utf8))
        XCTAssertEqual(RangeFixture.probeCount - before, 4)
        XCTAssertNil(reader.failure.retryable)
    }

    @MainActor func testUntaggedDNUsesOneWholeResponseAndNeverCombinesAProxyFragment() async {
        for capped in [false, true] {
            let reader = StreamReader(capture: nil, configuration: configuration, stage: true)
            defer { reader.close() }
            let before = RangeFixture.probeCount
            let query = request(capped ? "wave-header-dn-capped" : "wave-header-dn")
            let probe = RangeSink(StreamWindow(requested: 0, current: 0, length: 2, throughEnd: false))
            reader.start(probe, request: query)
            await fulfillment(of: [probe.done], timeout: 3)
            XCTAssertEqual(probe.bytes, Data("01".utf8))
            XCTAssertFalse(reader.stagedInFull)
            // Reserve priority before the first observeListen tick can start queue downloads.
            XCTAssertTrue(reader.canFill)
            reader.readAhead(true)
            for _ in 0..<100 {
                if RangeFixture.probeCount - before >= 2 && !reader.canFill { break }
                try? await Task.sleep(nanoseconds: 5000000)
            }
            XCTAssertEqual(reader.stagedInFull, !capped)
            XCTAssertFalse(reader.canFill, "A capped response must release the queue as well")
            XCTAssertEqual(RangeFixture.probeCount - before, 2)
            let seek = RangeSink(StreamWindow(requested: 7, current: 7, length: 0, throughEnd: true))
            reader.start(seek, request: query)
            await fulfillment(of: [seek.done], timeout: 3)
            XCTAssertEqual(seek.bytes, Data("789".utf8))
            XCTAssertEqual(RangeFixture.probeCount - before, capped ? 3 : 2)
            XCTAssertEqual(reader.stagedInFull, !capped)
        }
    }

    @MainActor func testWeaklyTaggedHeaderIsNotReplayedToWaveform() async {
        let reader = StreamReader(capture: nil, configuration: configuration)
        defer { reader.close() }
        let before = RangeFixture.probeCount
        for _ in 0..<2 {
            let head = RangeSink(StreamWindow(requested: 0, current: 0, length: 2, throughEnd: false))
            reader.start(head, request: request("wave-header-weak"))
            await fulfillment(of: [head.done], timeout: 3)
            XCTAssertEqual(head.bytes, Data("01".utf8))
        }
        XCTAssertEqual(RangeFixture.probeCount - before, 2)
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
        XCTAssertEqual(reader.validatedSize, 10)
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

    @MainActor func testCappedRangePinsLastModifiedForEntireRead() async {
        let reader = StreamReader(capture: nil, configuration: configuration)
        defer { reader.close() }
        let sink = RangeSink(StreamWindow(requested: 2, current: 0, length: 0, throughEnd: true))
        reader.start(sink, request: request("date-stable"))
        await fulfillment(of: [sink.done], timeout: 3)
        XCTAssertNil(sink.error)
        XCTAssertEqual(sink.bytes, Data("23456789".utf8))
    }

    @MainActor func testNoJoiningUnknownChangedOrIncompleteRepresentations() async {
        for scenario in ["untagged", "swapped", "resized", "truncated", "date-changed", "date-lost"] {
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

    func testCompletedConversionSupportsIndependentScansAfterDeckClose() async throws {
        let song = ConvertedTrack(original: request("original").url!, converted: request("converted"), capture: nil,
                                  configuration: configuration, staged: { _ in },
                                  direct: { _, _ in XCTFail("Unexpected fallback") })
        defer { song.close() }
        XCTAssertNil(song.bufferedAudio)
        let info = RangeSink(nil)
        song.request(info)
        await fulfillment(of: [info.done], timeout: 3)
        let path: URL
        do {
            let audio = try XCTUnwrap(song.bufferedAudio)
            path = audio.url
            XCTAssertEqual(path.pathExtension, "mp3")
            XCTAssertEqual(audio.bytes, 10)
            XCTAssertTrue(audio === song.bufferedAudio)
            song.close()
            // The request is serialized after close on the conversion worker.
            let closed = RangeSink(nil)
            song.request(closed)
            await fulfillment(of: [closed.done], timeout: 3)
            XCTAssertEqual((closed.error as? URLError)?.code, .cancelled)
            XCTAssertNil(song.bufferedAudio)
            XCTAssertEqual(try Data(contentsOf: audio.url), Data("0123456789".utf8))
        }
        XCTAssertFalse(FileManager.default.fileExists(atPath: path.path))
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

    func testOriginalRetryStagesOneCompleteFLACForIndependentCursors() async {
        let original = request("original-flac")
        let ready = expectation(description: "original without conversion")
        let song = ConvertedTrack(original: original.url!, converted: original, capture: nil,
                                  configuration: configuration, stageOriginal: true,
                                  staged: { XCTAssertFalse($0); ready.fulfill() },
                                  direct: { _, _ in XCTFail("Must not repeat failed range reads") })
        defer { song.close() }
        let tail = RangeSink(StreamWindow(requested: 7, current: 0, length: 0, throughEnd: true))
        let head = RangeSink(StreamWindow(requested: 0, current: 0, length: 7, throughEnd: false))
        song.request(tail)
        song.request(head)
        await fulfillment(of: [ready, head.done, tail.done], timeout: 3)
        XCTAssertEqual(head.mime, "audio/flac")
        XCTAssertNil(head.error)
        XCTAssertNil(tail.error)
        XCTAssertEqual(head.length, Int64(RangeFixture.flac.count))
        XCTAssertEqual(head.bytes + tail.bytes, RangeFixture.flac)
        XCTAssertNil(song.failure.problem)
    }

    func testOriginalRetryRejectsNonAudioAndDoesNotConvertOnConflict() async {
        for path in ["html", "bad-flac", "conflict"] {
            let original = request(path)
            let song = ConvertedTrack(original: original.url!, converted: original, capture: nil,
                                      configuration: configuration, stageOriginal: true,
                                      staged: { _ in XCTFail("Bad file staged") },
                                      direct: { _, _ in XCTFail("Unexpected redirect") })
            defer { song.close() }
            let sink = RangeSink(nil)
            song.request(sink)
            await fulfillment(of: [sink.done], timeout: 3)
            XCTAssertNotNil(sink.error)
            XCTAssertNil(song.bufferedAudio)
            XCTAssertEqual(song.failure.problem, path == "conflict" ? .http(409) : .response)
        }
    }

    func testOversizedOriginalKeepsRangeStreaming() async {
        let original = request("large-flac")
        let sink = RangeSink(nil)
        let song = ConvertedTrack(original: original.url!, converted: original, capture: nil,
                                  configuration: configuration, stageOriginal: true,
                                  staged: { _ in XCTFail("Over limit") }) { url, loading in
            XCTAssertEqual(url, original.url)
            loading.finish(nil)
        }
        defer { song.close() }
        song.request(sink)
        await fulfillment(of: [sink.done], timeout: 3)
        XCTAssertNil(song.bufferedAudio)
    }

    func testStreamFailureShowsOnlyAnAllowlistedReason() async {
        let reader = StreamReader(capture: nil, configuration: configuration)
        defer { reader.close() }
        let sink = RangeSink(nil)
        reader.start(sink, request: request("forbidden"))
        await fulfillment(of: [sink.done], timeout: 3)
        XCTAssertEqual(reader.failure.problem, .http(403))
        XCTAssertEqual(reader.failure.problem?.description, "Audio request failed (HTTP 403).")
        XCTAssertNil(sink.mime)
        XCTAssertTrue(sink.bytes.isEmpty)
        let tls = URLError(.serverCertificateUntrusted, userInfo: [NSLocalizedDescriptionKey: "private URL"])
        XCTAssertEqual(PlaybackProblem.classify(tls, fallback: .decoder), .secureConnection)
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
            XCTAssertNil(song.bufferedAudio)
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
            XCTAssertNil(song.bufferedAudio)
        }
    }
}
