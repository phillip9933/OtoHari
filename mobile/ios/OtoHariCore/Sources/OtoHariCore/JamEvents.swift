import Foundation

/// The DN stream carries every kind of event. Retain only the name, never the data.
/// A complete event requests a fresh session-scoped read, never a playback action.
struct JamEventReader {
    var library = false
    private var relevant = false
    private var prefix = [UInt8]()
    private var length = 0

    mutating func accept(_ byte: UInt8) throws -> Bool {
        if byte == 13 { return false }
        if byte != 10 {
            length += 1
            guard length <= 1_048_576 else { throw DNError.invalidResponse }
            if length <= 64 { prefix.append(byte) }
            return false
        }
        defer { prefix.removeAll(keepingCapacity: true); length = 0 }
        if length == 0 {
            defer { relevant = false }
            return relevant
        }
        if prefix.starts(with: "event:".utf8) {
            let name = String(decoding: prefix.dropFirst(6), as: UTF8.self)
                .trimmingCharacters(in: .whitespaces)
            relevant = length <= 64 && (library ? name == "library_changed" : ["stream.hello", "jam_changed", "jam_notice"].contains(name))
        }
        return false
    }
}

#if !canImport(FoundationNetworking)
public extension DroppedNeedle.LibrarySession {
    func readJamEvents(library: Bool = false, _ wake: @Sendable () async -> Void) async throws {
        guard client.liveEvents, !offlineOnly else { return }
        var call = request("events/stream")
        call.setValue("text/event-stream", forHTTPHeaderField: "Accept")
        call.timeoutInterval = 45
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.urlCache = nil
        let connection = URLSession(configuration: config, delegate: NoRedirect(), delegateQueue: nil)
        defer { connection.invalidateAndCancel() }
        let (bytes, response) = try await connection.bytes(for: call)
        guard let http = response as? HTTPURLResponse, http.statusCode == 200,
              http.mimeType == "text/event-stream" else { return }
        var reader = JamEventReader()
        reader.library = library
        for try await byte in bytes {
            if try reader.accept(byte) {
                guard !Task.isCancelled, !offlineOnly else { return }
                await wake()
            }
        }
    }
}
#endif
