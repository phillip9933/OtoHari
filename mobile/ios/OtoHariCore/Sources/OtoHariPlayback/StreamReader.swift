import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// End offsets are exclusive. A nil window asks only for content information.
struct StreamWindow {
    let offset: Int64
    let end: Int64?

    init?(requested: Int64, current: Int64, length: Int, throughEnd: Bool) {
        guard requested >= 0 else { return nil }
        offset = max(current, requested)
        if throughEnd { end = nil }
        else {
            let (upper, overflow) = requested.addingReportingOverflow(Int64(length))
            guard !overflow, upper > offset else { return nil }
            end = upper
        }
    }
}

protocol StreamSink: AnyObject {
    var isCancelled: Bool { get }
    var window: StreamWindow? { get }
    func describe(mime: String, length: Int64, seekable: Bool)
    func receive(_ data: Data)
    func finish(_ error: Error?)
}

/// A single player item can read the head, tail and seek ranges concurrently.
/// AVFoundation can need data while the UI is querying the current player item.
/// Serialize all read state and session callbacks independently of the UI.
final class StreamReader: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    private final class Read {
        let sink: StreamSink
        let request: URLRequest
        let metadataOnly: Bool
        var offset: Int64
        var end: Int64?
        var response: StreamRange?
        var identity: String?
        var continuations = 0
        var retries = 0
        var validated = false

        init(_ sink: StreamSink, _ request: URLRequest) {
            self.sink = sink
            self.request = request
            if let window = sink.window {
                offset = window.offset
                end = window.end
                metadataOnly = false
            } else {
                offset = 0
                end = 2
                metadataOnly = true
            }
        }
    }

    let worker = DispatchQueue(label: "app.otohari.original-audio", qos: .userInitiated)
    private let capture: PlaybackCapture?
    let failure = StreamFailure()
    private var reads: [Int: (task: URLSessionDataTask, read: Read)] = [:]
    private var connection: URLSession?
    private var total: Int64?
    private var tag: String?

    init(capture: PlaybackCapture?, configuration: URLSessionConfiguration = .ephemeral) {
        self.capture = capture
        super.init()
        configuration.urlCache = nil
        configuration.urlCredentialStorage = nil
        configuration.httpCookieStorage = nil
        let delegate = OperationQueue()
        delegate.maxConcurrentOperationCount = 1
        delegate.underlyingQueue = worker
        connection = URLSession(configuration: configuration, delegate: self, delegateQueue: delegate)
    }

    func close() {
        worker.async { [self] in
            connection?.invalidateAndCancel()
            connection = nil
            for id in Array(reads.keys) { finish(id, URLError(.cancelled)) }
        }
    }

    func cancel(_ sink: StreamSink) {
        worker.async { [self] in
            if let id = reads.first(where: { $0.value.read.sink === sink })?.key {
                reads.removeValue(forKey: id)?.task.cancel()
            }
        }
    }

    func start(_ sink: StreamSink, request: URLRequest) {
        worker.async { [self] in
            guard !sink.isCancelled else { return }
            send(Read(sink, request))
        }
    }

    private func send(_ read: Read) {
        guard !read.sink.isCancelled else { return }
        guard let connection else { read.sink.finish(URLError(.cancelled)); return }
        var query = read.request
        query.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        if let tag { query.setValue(tag, forHTTPHeaderField: "If-Match") }
        let last = read.end.map { String($0 - 1) } ?? ""
        query.setValue("bytes=\(read.offset)-\(last)", forHTTPHeaderField: "Range")
        let task = connection.dataTask(with: query)
        reads[task.taskIdentifier] = (task, read)
        task.resume()
    }

    private func finish(_ id: Int, _ error: Error?) {
        guard let (task, read) = reads.removeValue(forKey: id) else { return }
        // Only cancel the underlying URLSessionDataTask when aborting early or on error.
        // Cancelling a task that has already delivered its full Content-Length sends an
        // unnecessary TCP/HTTP2 RST_STREAM and prevents keep-alive reuse.
        let completed = error == nil && !read.metadataOnly && read.response.map { read.offset >= $0.end } == true
        if !completed { task.cancel() }
        if !read.sink.isCancelled {
            failure.record(error)
            read.sink.finish(error)
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    private static func retryDelay(for http: HTTPURLResponse, attempt: Int) -> TimeInterval {
        if let raw = http.value(forHTTPHeaderField: "Retry-After")?.trimmingCharacters(in: .whitespaces),
           let seconds = Double(raw), seconds.isFinite, seconds > 0 {
            return min(3.0, max(0.25, seconds))
        }
        return min(3.0, 0.5 * Double(1 << attempt))
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        let id = dataTask.taskIdentifier
        guard let read = reads[id]?.read, !read.sink.isCancelled, let http = response as? HTTPURLResponse else {
            completionHandler(.cancel)
            finish(id, URLError(.badServerResponse))
            return
        }
        // DN's per-user direct stream gate returns 429 + Retry-After when concurrent
        // playback, prefetch, or scan reads momentarily saturate its slots.
        if http.statusCode == 429 || http.statusCode == 503 {
            completionHandler(.cancel)
            if read.retries < 3, connection != nil {
                reads.removeValue(forKey: id)
                read.response = nil
                let delay = Self.retryDelay(for: http, attempt: read.retries)
                read.retries += 1
                worker.asyncAfter(deadline: .now() + delay) { [weak self] in
                    self?.send(read)
                }
            } else {
                finish(id, URLError(.timedOut))
            }
            return
        }
        guard let mime = response.mimeType?.lowercased(), StreamRange.audio(mime),
              let range = StreamRange(status: http.statusCode, header: http.value(forHTTPHeaderField: "Content-Range"),
                                      offset: read.offset, length: response.expectedContentLength,
                                      coding: http.value(forHTTPHeaderField: "Content-Encoding")),
              total == nil || total == range.total else {
            completionHandler(.cancel)
            finish(id, URLError(.badServerResponse))
            return
        }
        let raw = http.value(forHTTPHeaderField: "ETag")
        let strong = StreamRange.strongTag(raw)
        guard tag == nil || tag == strong else {
            completionHandler(.cancel)
            finish(id, URLError(.badServerResponse))
            return
        }
        total = range.total
        tag = strong
        let stableValidator = strong != nil || range.cacheIdentity(
            tag: raw,
            modified: http.value(forHTTPHeaderField: "Last-Modified"),
            date: http.value(forHTTPHeaderField: "Date"),
            request: id
        )?.hasPrefix("modified:") == true
        read.validated = stableValidator
        read.response = range
        if capture != nil {
            read.identity = range.cacheIdentity(tag: raw, modified: http.value(forHTTPHeaderField: "Last-Modified"),
                                                date: http.value(forHTTPHeaderField: "Date"), request: id)
        }
        read.end = min(range.total, read.end ?? range.total)
        if read.continuations == 0 {
            read.sink.describe(mime: mime, length: range.total,
                seekable: http.statusCode == 206 || http.value(forHTTPHeaderField: "Accept-Ranges")?.lowercased() == "bytes")
        }
        if read.metadataOnly {
            completionHandler(.cancel)
            finish(id, nil)
        } else { completionHandler(.allow) }
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        let id = dataTask.taskIdentifier
        guard let read = reads[id]?.read, let end = read.end, read.offset < end else { return }
        guard !read.sink.isCancelled, let range = read.response, Int64(data.count) <= range.end - read.offset else {
            finish(id, URLError(.badServerResponse))
            return
        }
        if let identity = read.identity {
            capture?.receive(data, at: read.offset, total: range.total, identity: identity)
        }
        let count = min(Int(end - read.offset), data.count)
        read.sink.receive(data.prefix(count))
        read.offset += Int64(count)
        if read.offset == end { finish(id, nil) }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let id = task.taskIdentifier
        guard let read = reads[id]?.read else { return }
        // A proxy may cap a successful range. Continue only across exact response
        // boundaries, with a strong validator and a bound on request amplification.
        if let error { finish(id, error); return }
        guard let range = read.response, read.offset == range.end else {
            finish(id, URLError(.networkConnectionLost))
            return
        }
        guard let end = read.end, read.offset < end, read.validated, read.continuations < 32 else {
            finish(id, URLError(.badServerResponse))
            return
        }
        reads.removeValue(forKey: id)
        read.response = nil
        read.continuations += 1
        send(read)
    }
}
