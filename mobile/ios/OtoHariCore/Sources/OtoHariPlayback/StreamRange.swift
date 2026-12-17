import Foundation

/// AVFoundation expects an exact byte offset even when seeking backward.
/// DN returns an inclusive last byte. Internally the upper bound is exclusive.
struct StreamRange {
    static func audio(_ mime: String?) -> Bool {
        guard let mime = mime?.lowercased() else { return false }
        return mime.hasPrefix("audio/") || ["application/ogg", "application/flac", "application/octet-stream"].contains(mime)
    }

    let start: Int64
    let end: Int64
    let total: Int64

    init?(status: Int, header: String?, offset: Int64, length: Int64, coding: String?) {
        guard offset >= 0, coding == nil || coding?.lowercased() == "identity" else { return nil }
        if status == 200 {
            guard header == nil, offset == 0, length > 0 else { return nil }
            start = 0
            end = length
            total = length
            return
        }
        guard status == 206, let header, header.lowercased().hasPrefix("bytes ") else { return nil }
        let span = header.dropFirst(6).split(separator: "/", omittingEmptySubsequences: false)
        func decimal(_ token: Substring) -> Int64? {
            guard token.utf8.allSatisfy({ (48...57).contains($0) }) else { return nil }
            return Int64(token)
        }
        guard span.count == 2, let size = decimal(span[1]) else { return nil }
        let bounds = span[0].split(separator: "-", omittingEmptySubsequences: false)
        guard bounds.count == 2, let first = decimal(bounds[0]), let last = decimal(bounds[1]),
              first == offset, last >= first, last < size, length < 0 || length == last + 1 - first else { return nil }
        start = first
        end = last + 1
        total = size
    }
}
