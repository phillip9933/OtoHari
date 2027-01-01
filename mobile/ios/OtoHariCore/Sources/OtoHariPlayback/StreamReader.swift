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
        // A full, untagged response may be captured but must never authorize a second response.
        var canContinue: Bool {
            guard let identity else { return false }
            return identity.hasPrefix("etag:") || identity.hasPrefix("modified:")
        }
        var responseMime: String?
        var fillingHeader = false
        var described = false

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
    // The main actor only needs the validated length, never the mutable
    // range cursor or a synchronous hop onto the resource loader's queue.
    private let sizeLock = NSLock()
    private var total: Int64?
    var validatedSize: Int64? { sizeLock.withLock { total } }
    private var tag: String?

    // The independent waveform and fade decoders often probe the same file header
    // as playback. Reuse only complete, already received windows on this item.
    // Larger reads keep their own HTTP cursor and all normal validation.
    private final class Header {
        let request: URLRequest
        let mime: String
        let length: Int64
        let seekable: Bool
        var bytes = Data()

        init(request: URLRequest, mime: String, length: Int64, seekable: Bool) {
            self.request = request
            self.mime = mime
            self.length = length
            self.seekable = seekable
        }

        func matches(_ query: URLRequest) -> Bool {
            request.url == query.url && query.httpMethod == "GET" && query.httpBody == nil &&
                query.httpBodyStream == nil && request.allHTTPHeaderFields == query.allHTTPHeaderFields
        }

        func append(_ data: Data, at offset: Int64) {
            let remaining = 512 * 1024 - bytes.count
            // AVFoundation can probe the first bytes and then restart from zero.
            // A matching strong tag lets us append just the new contiguous suffix.
            guard remaining > 0, offset >= 0, offset <= Int64(bytes.count) else { return }
            let overlap = bytes.count - Int(offset)
            guard overlap < data.count else { return }
            bytes.append(data.dropFirst(overlap).prefix(remaining))
        }

        func satisfy(_ read: Read) -> Bool {
            guard matches(read.request) else { return false }
            let end = min(read.end ?? length, length)
            if !read.metadataOnly && (end <= read.offset || end > Int64(bytes.count)) { return false }
            read.sink.describe(mime: mime, length: length, seekable: seekable)
            if !read.metadataOnly { read.sink.receive(bytes.subdata(in: Int(read.offset)..<Int(end))) }
            read.sink.finish(nil)
            return true
        }
    }
    private var header: Header?

    // Temporary, per-item prefix. No offline index entry or durable file.
    // Every cursor and disk operation runs on the same queue as range validation.
    private final class Prefix {
        let storage: CapturedAudio
        let file: FileHandle
        var count: Int64 = 0
        init(length: Int64) throws {
            storage = try CapturedAudio(bytes: length)
            file = try FileHandle(forUpdating: storage.url)
        }
        deinit { try? file.close() }
        func append(_ data: Data, at start: Int64) throws {
            guard start <= count, count - start < data.count else { return }
            let suffix = data.dropFirst(Int(count - start))
            try file.seek(toOffset: UInt64(count))
            try file.write(contentsOf: suffix)
            count += Int64(suffix.count)
        }
        func block(from start: Int64, to end: Int64) throws -> Data {
            let size = Int(min(512 * 1024, end - start))
            try file.seek(toOffset: UInt64(start))
            guard let bytes = try file.read(upToCount: size), bytes.count == size else {
                throw CocoaError(.fileReadUnknown)
            }
            return bytes
        }
    }

    private final class Ahead: StreamSink {
        let window: StreamWindow?
        var isCancelled = false
        var checkingProgress = false
        init(_ offset: Int64) {
            window = StreamWindow(requested: offset, current: offset, length: 0, throughEnd: true)
        }
        func describe(mime: String, length: Int64, seekable: Bool) {}
        func receive(_ data: Data) {}
        func finish(_ error: Error?) {}
    }

    private let stage: Bool
    private var prefix: Prefix?
    // DN DirectSpan may omit ETag. Such a response can be used on its own,
    // but partial bodies from distinct requests must never be combined.
    private var untagged: Header?
    private var single: (id: Int, file: Prefix)?
    private var attempted = false
    private var enabled = false
    private var abandoned = false
    private var ahead: Ahead?
    private var cursors: [ObjectIdentifier: Read] = [:]
    private var completed: CapturedAudio?
    private var fillEligible = false
    var canFill: Bool { sizeLock.withLock { fillEligible && completed == nil } }
    var stagedInFull: Bool { sizeLock.withLock { completed != nil } }
    // Hold the file for the lifetime of a local decoder. Never publish
    // partial bytes, even when the header and duration are already known.
    var bufferedAudio: CapturedAudio? { sizeLock.withLock { completed } }

    func readAhead(_ value: Bool) {
        worker.async { [self] in
            guard connection != nil, enabled != value else { return }
            enabled = value
            if value { fill() } else { stopAhead() }
        }
    }

    private func fill() {
        guard enabled, !abandoned, connection != nil, reads.isEmpty, ahead == nil else { return }
        if let header, header.seekable, let prefix, prefix.count > 0, prefix.count < header.length {
            let sink = Ahead(prefix.count)
            ahead = sink
            send(Read(sink, header.request))
        } else if header == nil, let untagged, single == nil {
            let sink = Ahead(0)
            ahead = sink
            send(Read(sink, untagged.request))
        }
    }

    private func stopAhead() {
        guard let ahead else { return }
        ahead.isCancelled = true
        self.ahead = nil
        if let id = reads.first(where: { $0.value.read.sink === ahead })?.key {
            reads.removeValue(forKey: id)?.task.cancel()
            if single?.id == id { single = nil }
        }
        wakeCursors()
    }

    // Only watch while a decoder is caught up with the background transfer.
    // One timer per transfer keeps a busy waveform reader from queuing a
    // timeout per packet. Never cancel a newer request or an advancing one.
    private func watchProgress() {
        guard let ahead, !ahead.checkingProgress, let count = prefix?.count else { return }
        ahead.checkingProgress = true
        worker.asyncAfter(deadline: .now() + .milliseconds(750)) { [weak self, weak ahead] in
            guard let self, let ahead, self.ahead === ahead else { return }
            ahead.checkingProgress = false
            guard let current = self.prefix?.count, self.cursors.values.contains(where: {
                !$0.sink.isCancelled && $0.offset == current
            }) else { return }
            guard current == count else { self.watchProgress(); return }
            // Resume each waiting range from its first missing byte at
            // ordinary priority. Avoid immediately retrying the stalled fill.
            self.abandoned = true
            self.sizeLock.withLock { self.fillEligible = false }
            self.stopAhead()
        }
    }

    private func stage(_ data: Data, at offset: Int64) {
        guard stage, let header else { return }
        if !attempted && offset == 0 {
            attempted = true
            prefix = try? Prefix(length: header.length)
            if prefix != nil && header.seekable { sizeLock.withLock { fillEligible = true } }
        }
        guard let prefix else { return }
        do {
            try prefix.append(data, at: offset)
            if prefix.count == header.length { sizeLock.withLock { completed = prefix.storage } }
            wakeCursors()
        } catch {
            // Disk pressure must never interrupt the audible network read.
            self.prefix = nil
            sizeLock.withLock { fillEligible = false }
            stopAhead()
            wakeCursors()
        }
    }

    private func wakeCursors() {
        for id in Array(cursors.keys) { serve(id) }
    }

    // Serve a block per turn. A decoder at the live edge can follow the same
    // transfer. A seek beyond it always gets a normal, independent range.
    private func serve(_ id: ObjectIdentifier) {
        guard let read = cursors[id] else { return }
        guard !read.sink.isCancelled else { cursors[id] = nil; return }
        if let prefix, let end = read.end, read.offset < prefix.count {
            do {
                let bytes = try prefix.block(from: read.offset, to: min(end, prefix.count))
                read.offset += Int64(bytes.count)
                read.sink.receive(bytes)
                if read.offset == end {
                    cursors[id] = nil
                    read.sink.finish(nil)
                } else if read.offset < prefix.count {
                    worker.async { [self] in serve(id) }
                } else if ahead == nil {
                    cursors[id] = nil
                    send(read)
                } else {
                    watchProgress()
                }
                return
            } catch {
                sizeLock.withLock { completed = nil; fillEligible = false }
                self.prefix = nil
                // Without a prefix the transfer cannot serve any follower,
                // and its progress timer can no longer wake stalled decoders.
                // Detach this cursor before resuming the others to send it once.
                cursors[id] = nil
                stopAhead()
                wakeCursors()
                send(read)
                return
            }
        }
        if ahead == nil || prefix == nil {
            cursors[id] = nil
            send(read)
        } else {
            watchProgress()
        }
    }

    init(capture: PlaybackCapture?, configuration: URLSessionConfiguration = .ephemeral, stage: Bool = false) {
        self.stage = stage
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
            header = nil
            enabled = false
            ahead?.isCancelled = true
            ahead = nil
            prefix = nil
            single = nil
            untagged = nil
            sizeLock.withLock { completed = nil; fillEligible = false }
            for read in cursors.values where !read.sink.isCancelled { read.sink.finish(URLError(.cancelled)) }
            cursors.removeAll()
            for id in Array(reads.keys) { finish(id, URLError(.cancelled)) }
        }
    }

    func cancel(_ sink: StreamSink) {
        worker.async { [self] in
            cursors[ObjectIdentifier(sink)] = nil
            if let id = reads.first(where: { $0.value.read.sink === sink })?.key {
                reads.removeValue(forKey: id)?.task.cancel()
                if single?.id == id { single = nil }
                fill()
            }
        }
    }

    func start(_ sink: StreamSink, request: URLRequest) {
        worker.async { [self] in
            guard !sink.isCancelled else { return }
            let read = Read(sink, request)
            if connection != nil, header?.satisfy(read) == true { return }
            if let header, header.matches(request), let prefix, !read.metadataOnly,
               read.offset < header.length, read.offset <= prefix.count,
               (read.end ?? header.length) <= prefix.count || ahead != nil {
                read.end = min(read.end ?? header.length, header.length)
                read.described = true
                read.sink.describe(mime: header.mime, length: header.length, seekable: header.seekable)
                let id = ObjectIdentifier(sink)
                cursors[id] = read
                serve(id)
                return
            }
            send(read)
        }
    }

    private func send(_ read: Read) {
        guard !read.sink.isCancelled else { return }
        guard let connection else { read.sink.finish(URLError(.cancelled)); return }
        var query = read.request
        query.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        if let tag { query.setValue(tag, forHTTPHeaderField: "If-Match") }
        else if let identity = read.identity, identity.hasPrefix("modified:") {
            query.setValue(String(identity.dropFirst("modified:".count)), forHTTPHeaderField: "If-Range")
        }
        let last = read.end.map { String($0 - 1) } ?? ""
        query.setValue("bytes=\(read.offset)-\(last)", forHTTPHeaderField: "Range")
        let task = connection.dataTask(with: query)
        // Prioritize active playback/seeks over read-ahead without starving
        // full-song background fill under URLSessionTask.lowPriority.
        task.priority = read.sink is Ahead ? URLSessionTask.defaultPriority : URLSessionTask.highPriority
        reads[task.taskIdentifier] = (task, read)
        task.resume()
    }

    private func finish(_ id: Int, _ error: Error?, problem: PlaybackProblem? = nil) {
        guard let (task, read) = reads.removeValue(forKey: id) else { return }
        // Only cancel the underlying URLSessionDataTask when aborting early or on error.
        // Cancelling a task that has already delivered its full Content-Length sends an
        // unnecessary TCP/HTTP2 RST_STREAM and prevents keep-alive reuse.
        let completed = error == nil && !read.metadataOnly && read.response.map { read.offset >= $0.end } == true
        if !completed { task.cancel() }
        if single?.id == id { single = nil }
        if read.sink is Ahead {
            ahead = nil
            if error != nil {
                abandoned = true
                sizeLock.withLock { fillEligible = false }
            }
            wakeCursors()
            return
        }
        if !read.sink.isCancelled {
            failure.record(error, problem: problem)
            read.sink.finish(error)
        }
        if error == nil { fill() }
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
            if !(read.sink is Ahead), read.retries < 3, connection != nil {
                reads.removeValue(forKey: id)
                read.response = nil
                let delay = Self.retryDelay(for: http, attempt: read.retries)
                read.retries += 1
                worker.asyncAfter(deadline: .now() + delay) { [weak self] in
                    self?.send(read)
                }
            } else {
                finish(id, URLError(.timedOut), problem: .http(http.statusCode))
            }
            return
        }
        guard http.statusCode == 200 || http.statusCode == 206 else {
            completionHandler(.cancel)
            finish(id, URLError(.badServerResponse), problem: .http(http.statusCode))
            return
        }
        guard let mime = response.mimeType?.lowercased(), StreamRange.audio(mime) else {
            completionHandler(.cancel)
            finish(id, URLError(.badServerResponse), problem: .response)
            return
        }
        guard let range = StreamRange(status: http.statusCode, header: http.value(forHTTPHeaderField: "Content-Range"),
                                      offset: read.offset, length: response.expectedContentLength,
                                      coding: http.value(forHTTPHeaderField: "Content-Encoding")),
              total == nil || total == range.total else {
            completionHandler(.cancel)
            finish(id, URLError(.badServerResponse), problem: .range)
            return
        }
        let raw = http.value(forHTTPHeaderField: "ETag")
        let strong = StreamRange.strongTag(raw)
        // Validate each continuation before any of its bytes reach the live decoder.
        let identity = range.cacheIdentity(tag: raw, modified: http.value(forHTTPHeaderField: "Last-Modified"),
                                           date: http.value(forHTTPHeaderField: "Date"), request: id)
        guard tag == nil || tag == strong,
              read.continuations == 0 || (read.canContinue && identity == read.identity && read.responseMime == mime),
              !(read.sink is Ahead || read.described) || (header ?? untagged)?.mime == mime else {
            completionHandler(.cancel)
            finish(id, URLError(.badServerResponse), problem: .range)
            return
        }
        sizeLock.withLock { total = range.total }
        tag = strong
        read.identity = identity
        read.responseMime = mime
        read.response = range
        read.end = min(range.total, read.end ?? range.total)
        if read.continuations == 0 {
            let seekable = http.statusCode == 206 || http.value(forHTTPHeaderField: "Accept-Ranges")?.lowercased() == "bytes"
            if header == nil, read.request.httpMethod == "GET", read.request.httpBody == nil,
               read.request.httpBodyStream == nil {
                let info = Header(request: read.request, mime: mime, length: range.total, seekable: seekable)
                if strong != nil {
                    header = info
                    untagged = nil
                    single = nil
                    sizeLock.withLock { fillEligible = false }
                } else if stage && raw == nil && !abandoned && range.total <= OfflineLibrary.limit {
                    if untagged == nil {
                        untagged = info
                        // Reserve the first playback tick for this song, before
                        // the queue scheduler can start another full download.
                        // No bytes from this probe are joined to the next response.
                        sizeLock.withLock { fillEligible = true }
                    }
                    if !read.metadataOnly && single == nil && range.start == 0 && range.end == range.total &&
                        read.end == range.total && untagged?.matches(read.request) == true &&
                        untagged?.mime == mime, let file = try? Prefix(length: range.total) {
                        single = (id, file)
                        sizeLock.withLock { fillEligible = true }
                    }
                }
            }
            if read.sink is Ahead && header == nil && single?.id != id {
                completionHandler(.cancel)
                finish(id, URLError(.badServerResponse), problem: .range)
                return
            }
            read.fillingHeader = strong != nil && header?.matches(read.request) == true && header?.mime == mime
            if !read.described { read.sink.describe(mime: mime, length: range.total, seekable: seekable) }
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
            finish(id, URLError(.badServerResponse), problem: .range)
            return
        }
        if let identity = read.identity {
            capture?.receive(data, at: read.offset, total: range.total, identity: identity)
        }
        if let single, single.id == id {
            do {
                try single.file.append(data, at: read.offset)
                if single.file.count == range.total {
                    prefix = single.file
                    header = untagged
                    untagged = nil
                    self.single = nil
                    sizeLock.withLock { completed = single.file.storage }
                }
            } catch {
                self.single = nil
                abandoned = true
                sizeLock.withLock { fillEligible = false }
                if read.sink is Ahead { finish(id, error); return }
            }
        }
        if read.fillingHeader {
            header?.append(data, at: read.offset)
            stage(data, at: read.offset)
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
        guard let end = read.end, read.offset < end, read.canContinue, read.continuations < 32 else {
            finish(id, URLError(.badServerResponse), problem: .range)
            return
        }
        reads.removeValue(forKey: id)
        read.response = nil
        read.continuations += 1
        send(read)
    }
}
