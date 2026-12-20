#if os(iOS) || os(tvOS)
import Combine
import Foundation
import OtoHariCore
import CryptoKit

@MainActor
public final class AmbientMediaStore: ObservableObject {
    public static let shared = AmbientMediaStore()

    @Published public private(set) var states: [AmbientScene: AmbientDownloadState] = [:]
    private let directory: URL
    private var attempts: [AmbientScene: UUID] = [:]
    private var tasks: [AmbientScene: Task<Void, Never>] = [:]

    public init(directory: URL? = nil) {
        self.directory = directory ?? Self.defaultDirectory()
        refresh()
    }

    public static func defaultDirectory() -> URL {
        #if os(tvOS)
        let base = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        #else
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        #endif
        return base.appendingPathComponent("Ambient", isDirectory: true)
    }

    public func verifiedFile(for scene: AmbientScene) -> URL? {
        let url = directory.appendingPathComponent(scene.filename, isDirectory: false)
        guard let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey]),
              values.isRegularFile == true,
              Int64(values.fileSize ?? 0) == scene.expectedBytes else { return nil }
        return url
    }

    public var downloadedBytes: Int64 {
        AmbientScene.allCases.reduce(0) { sum, scene in
            sum + (verifiedFile(for: scene) != nil ? scene.expectedBytes : 0)
        }
    }

    public func state(for scene: AmbientScene) -> AmbientDownloadState {
        states[scene] ?? (verifiedFile(for: scene) != nil ? .downloaded : .notDownloaded)
    }

    public func refresh() {
        var next: [AmbientScene: AmbientDownloadState] = [:]
        for scene in AmbientScene.allCases {
            if tasks[scene] != nil, let existing = states[scene] {
                next[scene] = existing
            } else {
                next[scene] = verifiedFile(for: scene) != nil ? .downloaded : .notDownloaded
            }
        }
        states = next
    }

    public func download(_ scene: AmbientScene) {
        guard tasks[scene] == nil else { return }
        if verifiedFile(for: scene) != nil {
            states[scene] = .downloaded
            return
        }
        states[scene] = .downloading(bytes: 0, total: scene.expectedBytes)
        let attempt = UUID()
        attempts[scene] = attempt
        tasks[scene] = Task { [weak self] in
            guard let self else { return }
            defer {
                if self.attempts[scene] == attempt {
                    self.tasks[scene] = nil
                    self.attempts[scene] = nil
                }
            }
            do {
                try Task.checkCancellation()
                try await self.fetchAndVerify(scene, attempt: attempt)
                if self.attempts[scene] == attempt { self.states[scene] = .downloaded }
            } catch {
                guard self.attempts[scene] == attempt else { return }
                self.states[scene] = .failed("Couldn’t download video. Check your connection.")
            }
        }
    }

    public func cancel(_ scene: AmbientScene) {
        tasks.removeValue(forKey: scene)?.cancel()
        attempts[scene] = nil
        states[scene] = verifiedFile(for: scene) != nil ? .downloaded : .notDownloaded
    }

    public func remove(_ scene: AmbientScene) {
        tasks.removeValue(forKey: scene)?.cancel()
        attempts[scene] = nil
        try? FileManager.default.removeItem(at: directory.appendingPathComponent(scene.filename, isDirectory: false))
        states[scene] = .notDownloaded
    }

    private func fetchAndVerify(_ scene: AmbientScene, attempt: UUID) async throws {
        try prepareDirectory()
        let part = directory.appendingPathComponent(scene.filename + "." + attempt.uuidString + ".part")
        let target = directory.appendingPathComponent(scene.filename, isDirectory: false)
        try? FileManager.default.removeItem(at: part)
        let progress: @Sendable (Int64) -> Void = { [weak self] bytes in
            Task { @MainActor [weak self] in
                guard let self, self.attempts[scene] == attempt else { return }
                self.states[scene] = .downloading(bytes: bytes, total: scene.expectedBytes)
            }
        }
        do {
            let outcome = try await AmbientStreamTransfer.fetch(
                url: scene.downloadURL,
                scene: scene,
                destination: part,
                allowRedirect: true,
                progress: progress
            )
            if case let .redirect(assetURL) = outcome {
                try Task.checkCancellation()
                try? FileManager.default.removeItem(at: part)
                let finalOutcome = try await AmbientStreamTransfer.fetch(
                    url: assetURL,
                    scene: scene,
                    destination: part,
                    allowRedirect: false,
                    progress: progress
                )
                guard case .completed = finalOutcome else { throw AmbientTransferError.invalidResponse }
            }
            try Task.checkCancellation()
            #if os(iOS)
            try? FileManager.default.setAttributes(
                [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication],
                ofItemAtPath: part.path
            )
            #endif
            if FileManager.default.fileExists(atPath: target.path) {
                try FileManager.default.removeItem(at: target)
            }
            try FileManager.default.moveItem(at: part, to: target)
        } catch {
            try? FileManager.default.removeItem(at: part)
            throw error
        }
    }

    private func prepareDirectory() throws {
        #if os(iOS)
        try FileManager.default.createDirectory(
            at: directory,
            withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication]
        )
        #else
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        #endif
        var mutable = directory
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? mutable.setResourceValues(values)
    }
}

private enum AmbientTransferError: Error {
    case invalidResponse
    case oversized
    case checksumMismatch
}

private enum AmbientTransferOutcome: Sendable {
    case completed
    case redirect(URL)
}

private final class AmbientStreamTransfer: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    private let scene: AmbientScene
    private let destination: URL
    private let allowRedirect: Bool
    private let progress: @Sendable (Int64) -> Void
    private let lock = NSLock()
    private var continuation: CheckedContinuation<AmbientTransferOutcome, Error>?
    private var handle: FileHandle?
    private var hasher = SHA256()
    private var written: Int64 = 0
    private var lastReported: Int64 = 0
    private var redirectTarget: URL?
    private var failed: Error?
    private var cancelled = false
    private var activeTask: URLSessionDataTask?
    private var session: URLSession?

    private init(
        scene: AmbientScene,
        destination: URL,
        allowRedirect: Bool,
        progress: @escaping @Sendable (Int64) -> Void
    ) {
        self.scene = scene
        self.destination = destination
        self.allowRedirect = allowRedirect
        self.progress = progress
    }

    static func fetch(
        url: URL,
        scene: AmbientScene,
        destination: URL,
        allowRedirect: Bool,
        progress: @escaping @Sendable (Int64) -> Void
    ) async throws -> AmbientTransferOutcome {
        let transfer = AmbientStreamTransfer(
            scene: scene,
            destination: destination,
            allowRedirect: allowRedirect,
            progress: progress
        )
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { cont in
                transfer.start(url: url, continuation: cont)
            }
        } onCancel: {
            transfer.cancel()
        }
    }

    private func start(url: URL, continuation: CheckedContinuation<AmbientTransferOutcome, Error>) {
        lock.lock()
        guard !cancelled else {
            lock.unlock()
            continuation.resume(throwing: CancellationError())
            return
        }
        self.continuation = continuation
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.urlCache = nil
        config.timeoutIntervalForRequest = 30
        config.timeoutIntervalForResource = 300
        let queue = OperationQueue()
        queue.maxConcurrentOperationCount = 1
        let session = URLSession(configuration: config, delegate: self, delegateQueue: queue)
        self.session = session
        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        let task = session.dataTask(with: request)
        self.activeTask = task
        lock.unlock()
        task.resume()
    }

    private func cancel() {
        lock.lock()
        cancelled = true
        let task = activeTask
        let cont = continuation
        continuation = nil
        closeHandleLocked()
        let session = self.session
        self.session = nil
        lock.unlock()
        task?.cancel()
        session?.invalidateAndCancel()
        cont?.resume(throwing: CancellationError())
    }

    private func openFile() throws {
        lock.lock()
        defer { lock.unlock() }
        guard !cancelled else { throw CancellationError() }
        FileManager.default.createFile(atPath: destination.path, contents: nil)
        handle = try FileHandle(forWritingTo: destination)
    }

    private func closeHandleLocked() {
        try? handle?.close()
        handle = nil
    }

    private func finish(_ result: Result<AmbientTransferOutcome, Error>) {
        lock.lock()
        let cont = continuation
        continuation = nil
        closeHandleLocked()
        let session = self.session
        self.session = nil
        lock.unlock()
        session?.finishTasksAndInvalidate()
        if let cont {
            switch result {
            case .success(let value): cont.resume(returning: value)
            case .failure(let error): cont.resume(throwing: error)
            }
        }
    }

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        if allowRedirect,
           [302, 303, 307, 308].contains(response.statusCode),
           let location = response.value(forHTTPHeaderField: "Location"),
           let target = AmbientScene.allowedRedirect(location) {
            lock.lock()
            redirectTarget = target
            lock.unlock()
        } else {
            lock.lock()
            failed = AmbientTransferError.invalidResponse
            lock.unlock()
        }
        completionHandler(nil)
    }

    func urlSession(
        _ session: URLSession,
        dataTask: URLSessionDataTask,
        didReceive response: URLResponse,
        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
    ) {
        guard let http = response as? HTTPURLResponse else {
            lock.lock()
            failed = AmbientTransferError.invalidResponse
            lock.unlock()
            completionHandler(.cancel)
            return
        }
        if http.statusCode == 200 {
            do {
                try openFile()
                completionHandler(.allow)
            } catch {
                lock.lock()
                failed = error
                lock.unlock()
                completionHandler(.cancel)
            }
        } else {
            lock.lock()
            if redirectTarget == nil {
                if allowRedirect, let archive = scene.archiveURL(for: http.statusCode) {
                    redirectTarget = archive
                } else if allowRedirect,
                   [302, 303, 307, 308].contains(http.statusCode),
                   let location = http.value(forHTTPHeaderField: "Location"),
                   let target = AmbientScene.allowedRedirect(location) {
                    redirectTarget = target
                } else {
                    failed = AmbientTransferError.invalidResponse
                }
            }
            lock.unlock()
            completionHandler(.cancel)
        }
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        lock.lock()
        guard failed == nil, let fh = handle else {
            lock.unlock()
            return
        }
        written += Int64(data.count)
        if written > scene.expectedBytes {
            failed = AmbientTransferError.oversized
            lock.unlock()
            dataTask.cancel()
            return
        }
        do {
            try fh.write(contentsOf: data)
            hasher.update(data: data)
            let reportNow = written - lastReported >= 131_072 || written == scene.expectedBytes
            let totalWritten = written
            if reportNow { lastReported = totalWritten }
            lock.unlock()
            if reportNow { progress(totalWritten) }
        } catch {
            failed = error
            lock.unlock()
            dataTask.cancel()
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        lock.lock()
        let target = redirectTarget
        let priorError = failed
        let bytes = written
        let digestHex = hasher.finalize().map { String(format: "%02x", $0) }.joined()
        lock.unlock()

        if let target {
            finish(.success(.redirect(target)))
            return
        }
        if let priorError {
            finish(.failure(priorError))
            return
        }
        if let error {
            finish(.failure(error))
            return
        }
        if scene.matchesDigest(bytes: bytes, digestHex: digestHex) {
            finish(.success(.completed))
        } else {
            finish(.failure(AmbientTransferError.checksumMismatch))
        }
    }
}
#endif
