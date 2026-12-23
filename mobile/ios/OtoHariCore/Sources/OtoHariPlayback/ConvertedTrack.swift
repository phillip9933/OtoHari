import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// DN can return a chunked conversion without an exact length or seekable ranges.
/// Stage it once so AVFoundation gets the actual byte count and independent seek cursors.
final class ConvertedTrack: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    private static let limit: Int64 = 96 * 1024 * 1024
    private static let directory = AudioStorage.Staging(
        FileManager.default.temporaryDirectory.appendingPathComponent("otohari-converted-playback", isDirectory: true))

    private enum Mode { case waiting, downloading, ready, direct(URL), failed, closed }
    private let worker = DispatchQueue(label: "app.otohari.converted-audio", qos: .userInitiated)
    private let capture: PlaybackCapture?
    private let original: URL
    // A manual retry may use the same spool for the unmodified DN file.
    private let stageOriginal: Bool
    private let conversionRequest: URLRequest
    let failure = StreamFailure()
    private let onStaged: (Bool) -> Void
    private let onDirect: (URL, StreamSink) -> Void
    private var session: URLSession!
    private var mode = Mode.waiting
    private var file: URL? // Worker-owned until the response is complete.
    private let bufferLock = NSLock()
    private var completed: CapturedAudio?
    var bufferedAudio: CapturedAudio? { bufferLock.withLock { completed } }
    private var handle: FileHandle?
    private var size: Int64 = 0
    private var type = ""
    private var pending: [ObjectIdentifier: StreamSink] = [:]

    init(original: URL, converted: URLRequest, capture: PlaybackCapture?,
         configuration config: URLSessionConfiguration = .ephemeral, stageOriginal: Bool = false,
         staged: @escaping (Bool) -> Void,
         direct: @escaping (URL, StreamSink) -> Void) {
        self.capture = capture
        self.original = original
        self.stageOriginal = stageOriginal
        var request = converted
        request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        self.conversionRequest = request
        onStaged = staged
        onDirect = direct
        super.init()
        let delegate = OperationQueue()
        delegate.maxConcurrentOperationCount = 1
        delegate.underlyingQueue = worker
        config.urlCache = nil
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        session = URLSession(configuration: config, delegate: self, delegateQueue: delegate)
    }

    func request(_ loading: StreamSink) {
        worker.async {
            guard !loading.isCancelled else { return }
            switch self.mode {
            case .waiting:
                self.pending[ObjectIdentifier(loading)] = loading
                self.mode = .downloading
                self.session.dataTask(with: self.conversionRequest).resume()
            case .downloading: self.pending[ObjectIdentifier(loading)] = loading
            case .ready: self.serve(loading)
            case let .direct(url): self.redirect(loading, to: url)
            case .failed: loading.finish(URLError(.cannotDecodeContentData))
            case .closed: loading.finish(URLError(.cancelled))
            }
        }
    }
    func cancel(_ loading: StreamSink) {
        worker.async { self.pending.removeValue(forKey: ObjectIdentifier(loading)) }
    }
    func close() {
        worker.async {
            self.mode = .closed
            self.session.invalidateAndCancel()
            self.drain { $0.finish(URLError(.cancelled)) }
            self.removeFile()
        }
    }
    private func removeFile() {
        bufferLock.withLock { completed = nil }
        try? handle?.close()
        handle = nil
        if let file { try? FileManager.default.removeItem(at: file); self.file = nil }
    }
    private func drain(_ action: (StreamSink) -> Void) {
        let all = Array(pending.values)
        pending.removeAll()
        for loading in all where !loading.isCancelled { action(loading) }
    }
    private func fail(_ message: String, cause: Error = URLError(.cannotDecodeContentData), problem: PlaybackProblem? = nil) {
        mode = .failed
        session.invalidateAndCancel()
        removeFile()
        let error = NSError(domain: "OtoHari.Conversion", code: 1,
                            userInfo: [NSLocalizedDescriptionKey: message, NSUnderlyingErrorKey: cause])
        failure.record(error, problem: problem ?? PlaybackProblem.classify(cause, fallback: stageOriginal ? .response : .conversion))
        drain { $0.finish(error) }
    }
    private func redirect(_ loading: StreamSink, to url: URL) {
        DispatchQueue.main.async { if !loading.isCancelled { self.onDirect(url, loading) } }
    }
    private func useDirect(_ url: URL) {
        mode = .direct(url)
        session.invalidateAndCancel()
        removeFile()
        drain { redirect($0, to: url) }
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        guard case .downloading = mode, let http = response as? HTTPURLResponse else { completionHandler(.cancel); return }
        if !stageOriginal && http.statusCode == 409 { completionHandler(.cancel); useDirect(original); return }
        let mime = http.mimeType?.lowercased() ?? ""
        guard http.statusCode == 200, StreamRange.audio(mime) else {
            completionHandler(.cancel)
            fail("DroppedNeedle could not return audio for this track.",
                 problem: http.statusCode == 200 ? .response : .http(http.statusCode))
            return
        }
        if stageOriginal && http.expectedContentLength > Self.limit {
            // Large songs remain streamable through the normal range reader.
            completionHandler(.cancel); useDirect(original); return
        }
        if !stageOriginal, http.value(forHTTPHeaderField: "Accept-Ranges")?.lowercased() == "bytes",
           response.expectedContentLength > 0, let url = conversionRequest.url {
            // DN can serve a compatible original directly even when a conversion was requested.
            completionHandler(.cancel); useDirect(url); return
        }
        guard response.expectedContentLength <= Self.limit else { completionHandler(.cancel); tooLarge(); return }
        guard let dir = try? Self.directory.ready() else { completionHandler(.cancel); fail("Device storage is unavailable for converted audio."); return }
        // Only use known decoder hints. Never take a filename from the response.
        let suffix: String
        switch mime {
        case "audio/mpeg", "audio/mp3": suffix = ".mp3"
        case "audio/ogg", "application/ogg": suffix = ".ogg"
        case "audio/flac", "application/flac", "audio/x-flac": suffix = ".flac"
        default: suffix = ""
        }
        let output = dir.appendingPathComponent(UUID().uuidString + suffix)
        guard FileManager.default.createFile(atPath: output.path, contents: nil,
                                             attributes: AudioStorage.attributes(directory: false)) else {
            completionHandler(.cancel); fail("Device storage is unavailable for converted audio."); return
        }
        file = output
        do { handle = try FileHandle(forWritingTo: output) }
        catch { completionHandler(.cancel); fail("Device storage is unavailable for converted audio."); return }
        type = mime
        completionHandler(.allow)
    }
    private func tooLarge() {
        fail("This conversion exceeds the 96 MiB playback buffer. Choose Original for this network to stream this track.")
    }
    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard case .downloading = mode, let handle else { return }
        guard Int64(data.count) <= Self.limit - size else { tooLarge(); return }
        do { try handle.write(contentsOf: data); size += Int64(data.count) }
        catch { fail("Device storage is unavailable for converted audio.") }
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard case .downloading = mode else { return }
        if let error { fail("The converted track could not be downloaded in full.", cause: error); return }
        guard let file, let http = task.response as? HTTPURLResponse,
              http.value(forHTTPHeaderField: "Content-Range") == nil,
              (http.value(forHTTPHeaderField: "Content-Encoding") ?? "identity").lowercased() == "identity" else {
            fail("DroppedNeedle returned an invalid conversion."); return
        }
        guard size > 0, http.expectedContentLength < 0 || http.expectedContentLength == size else {
            fail("The converted track could not be downloaded in full.", cause: URLError(.networkConnectionLost)); return
        }
        do { try handle?.close(); handle = nil }
        catch { fail("The converted track could not be read."); return }
        if stageOriginal {
            // Avoid misreporting an HTML/error body or a server-side conversion
            // as the original. Only serve the validated file to the decoder.
            do {
                let input = try FileHandle(forReadingFrom: file)
                defer { try? input.close() }
                guard try input.read(upToCount: 4) == Data("fLaC".utf8) else {
                    fail("The server did not return a FLAC file."); return
                }
                type = "audio/flac"
            } catch { fail("The staged audio could not be read."); return }
        }
        // Publish the same file to independent readers. No copy or cache opt-in needed.
        let audio = CapturedAudio(completedConversion: file, bytes: size)
        self.file = nil
        bufferLock.withLock { completed = audio }
        capture?.staged(file, bytes: size)
        mode = .ready
        let converted = !stageOriginal && http.value(forHTTPHeaderField: "Accept-Ranges")?.lowercased() == "none"
        DispatchQueue.main.async { self.onStaged(converted) }
        session.finishTasksAndInvalidate()
        drain(serve)
    }
    private func serve(_ loading: StreamSink) {
        guard let file = bufferedAudio?.url, !loading.isCancelled else { return }
        loading.describe(mime: type, length: size, seekable: true)
        do {
            if let window = loading.window {
                let start = window.offset
                guard start <= size else { throw URLError(.badServerResponse) }
                var remaining = min(size, window.end ?? size) - start
                let input = try FileHandle(forReadingFrom: file)
                defer { try? input.close() }
                try input.seek(toOffset: UInt64(start))
                while remaining > 0 && !loading.isCancelled {
                    guard let bytes = try input.read(upToCount: Int(min(remaining, 512 * 1024))), !bytes.isEmpty else { throw URLError(.cannotDecodeContentData) }
                    loading.receive(bytes)
                    remaining -= Int64(bytes.count)
                }
            }
            if !loading.isCancelled { loading.finish(nil) }
        } catch { if !loading.isCancelled { loading.finish(error) } }
    }
}
