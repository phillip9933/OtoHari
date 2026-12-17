import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Keep connection reuse and enforce the limit on decoded chunks, even for
/// compressed or chunked responses without a trustworthy Content-Length.
final class BoundedReplies: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    private typealias Response = (Data, URLResponse)
    private final class Transfer {
        let limit: Int
        let continuation: CheckedContinuation<Response, Error>
        var bytes = Data()
        var response: URLResponse?

        init(limit: Int, continuation: CheckedContinuation<Response, Error>) {
            self.limit = limit
            self.continuation = continuation
        }
    }

    // URLSession serializes delegate callbacks. Only registration and task
    // cancellation cross executors. A transfer is removed before completion.
    private let lock = NSLock()
    private var transfers = [Int: Transfer]()

    func fetch(_ request: URLRequest, in session: URLSession, limit: Int) async throws -> (Data, URLResponse) {
        guard limit >= 0 else { throw DNError.invalidResponse }
        let task = session.dataTask(with: request)
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                lock.withLock {
                    transfers[task.taskIdentifier] = Transfer(limit: limit, continuation: continuation)
                }
                if Task.isCancelled { task.cancel() } else { task.resume() }
            }
        } onCancel: {
            // A task cancelled before registration is handled above.
            if self.lock.withLock({ self.transfers[task.taskIdentifier] != nil }) { task.cancel() }
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    private func reject(_ task: URLSessionTask) {
        let transfer = lock.withLock { transfers.removeValue(forKey: task.taskIdentifier) }
        transfer?.continuation.resume(throwing: DNError.invalidResponse)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        guard let transfer = lock.withLock({ transfers[dataTask.taskIdentifier] }),
              response.expectedContentLength <= Int64(transfer.limit) else {
            reject(dataTask)
            completionHandler(.cancel)
            return
        }
        transfer.response = response
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard let transfer = lock.withLock({ transfers[dataTask.taskIdentifier] }) else { return }
        guard data.count <= transfer.limit - transfer.bytes.count else {
            reject(dataTask)
            dataTask.cancel()
            return
        }
        transfer.bytes.append(data)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard let transfer = lock.withLock({ transfers.removeValue(forKey: task.taskIdentifier) }) else { return }
        if let error { transfer.continuation.resume(throwing: error) }
        else if let response = transfer.response { transfer.continuation.resume(returning: (transfer.bytes, response)) }
        else { transfer.continuation.resume(throwing: DNError.invalidResponse) }
    }
}
