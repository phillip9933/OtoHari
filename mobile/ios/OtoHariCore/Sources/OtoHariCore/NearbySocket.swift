import Foundation
#if canImport(Darwin)
import Darwin
#else
import Glibc
#endif

struct NearbyLAN {
    let ip, mask: UInt32
    var host: String { [24, 16, 8, 0].map { String((ip >> $0) & 255) }.joined(separator: ".") }

    static func ip(_ text: String) -> UInt32? {
        let parts = text.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 4 else { return nil }
        var value: UInt32 = 0
        for part in parts {
            guard let n = UInt8(part), String(n) == part else { return nil }
            value = value << 8 | UInt32(n)
        }
        return isPrivate(value) ? value : nil
    }

    private static func isPrivate(_ value: UInt32) -> Bool {
        value >> 24 == 10 || value >> 20 == 0xac1 || value >> 16 == 0xc0a8
    }

    func neighbor(_ address: UInt32) -> Bool {
        let part = address & ~mask
        return Self.isPrivate(address) && address != ip && ip & mask == address & mask && part != 0 && part != ~mask
    }

    static func interface(ip: UInt32, mask: UInt32, flags: UInt32) -> NearbyLAN? {
        let required = UInt32(IFF_UP | IFF_RUNNING)
        // Only RFC 1918 subnets are eligible. A self-assigned 169.254 address
        // cannot be advertised even on an interface reporting a live link.
        guard flags & required == required, isPrivate(ip), (8...30).contains(mask.nonzeroBitCount),
              mask.leadingZeroBitCount == 0, mask.trailingZeroBitCount + mask.nonzeroBitCount == 32 else { return nil }
        return NearbyLAN(ip: ip, mask: mask)
    }

    static func active() -> [NearbyLAN] {
        var head: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&head) == 0 else { return [] }
        defer { freeifaddrs(head) }
        var rows: [NearbyLAN] = []
        var current = head
        while let item = current?.pointee {
            current = item.ifa_next
            guard String(cString: item.ifa_name).hasPrefix("en"),
                  let addr = item.ifa_addr, let netmask = item.ifa_netmask,
                  Int32(addr.pointee.sa_family) == AF_INET else { continue }
            func number(_ address: UnsafeMutablePointer<sockaddr>) -> UInt32 {
                address.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { $0.pointee.sin_addr.s_addr.bigEndian }
            }
            if let lan = interface(ip: number(addr), mask: number(netmask), flags: item.ifa_flags) {
                rows.append(lan)
            }
        }
        return rows
    }
}

/// A single nonblocking LAN stream, never an HTTP client. Run poll on a worker queue with bounded
/// deadlines. Cancellation marks the descriptor under lock. Only deinit releases the descriptor.
final class NearbySocket: @unchecked Sendable {
    private let fd: Int32
    private let lock = NSLock()
    private var cancelled = false

    init(accepted: Int32? = nil) throws {
        #if canImport(Darwin)
        let stream = SOCK_STREAM
        #else
        let stream = Int32(SOCK_STREAM.rawValue)
        #endif
        let raw = accepted ?? socket(AF_INET, stream, 0)
        guard raw >= 0 else { throw DNError.unsupported }
        guard fcntl(raw, F_SETFL, O_NONBLOCK) == 0 else { close(raw); throw DNError.unsupported }
        #if canImport(Darwin)
        var yes: Int32 = 1
        guard setsockopt(raw, SOL_SOCKET, SO_NOSIGPIPE, &yes, socklen_t(MemoryLayout<Int32>.size)) == 0 else {
            close(raw)
            throw DNError.unsupported
        }
        #endif
        fd = raw
    }

    deinit { close(fd) }

    func closeNow() {
        lock.lock()
        cancelled = true
        _ = shutdown(fd, Int32(SHUT_RDWR))
        lock.unlock()
    }

    func check() throws {
        lock.lock()
        defer { lock.unlock() }
        if cancelled { throw CancellationError() }
    }

    static func run<T: Sendable>(_ work: @escaping @Sendable (NearbySocket) throws -> T) async throws -> T {
        let channel = try NearbySocket()
        defer { channel.closeNow() }
        return try await channel.perform(work)
    }

    func perform<T: Sendable>(_ work: @escaping @Sendable (NearbySocket) throws -> T) async throws -> T {
        try await withTaskCancellationHandler(operation: {
            let value: T = try await withCheckedThrowingContinuation { result in
                DispatchQueue.global(qos: .userInitiated).async {
                    result.resume(with: Result { try self.check(); return try work(self) })
                }
            }
            try Task.checkCancellation()
            return value
        }, onCancel: { self.closeNow() })
    }

    private func ready(_ events: Int32, until end: TimeInterval) throws {
        var descriptor = pollfd(fd: fd, events: Int16(events), revents: 0)
        while ProcessInfo.processInfo.systemUptime < end {
            try check()
            let n = poll(&descriptor, 1, 200)
            if n < 0 && errno != EINTR { throw DNError.invalidResponse }
            if n > 0 {
                try check()
                guard descriptor.revents & Int16(events) != 0 else { throw DNError.invalidResponse }
                return
            }
        }
        throw DNError.expired
    }

    private func address(_ ip: UInt32, _ port: UInt16,
                         _ call: (UnsafeMutablePointer<sockaddr>, UnsafeMutablePointer<socklen_t>) -> Int32) -> (Int32, sockaddr_in) {
        var endpoint = sockaddr_in()
        var size = socklen_t(MemoryLayout<sockaddr_in>.size)
        #if canImport(Darwin)
        endpoint.sin_len = UInt8(size)
        #endif
        endpoint.sin_family = sa_family_t(AF_INET)
        endpoint.sin_port = port.bigEndian
        endpoint.sin_addr.s_addr = ip.bigEndian
        let result = withUnsafeMutablePointer(to: &endpoint) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { call($0, &size) }
        }
        return (result, endpoint)
    }

    func bindLocal(_ local: UInt32) throws {
        guard address(local, 0, { bind(fd, $0, $1.pointee) }).0 == 0 else { throw DNError.unsupported }
    }

    func listenOn(_ local: UInt32) throws -> UInt16 {
        try bindLocal(local)
        guard listen(fd, 2) == 0 else { throw DNError.unsupported }
        let (status, bound) = address(0, 0) { getsockname(fd, $0, $1) }
        guard status == 0 else { throw DNError.unsupported }
        return bound.sin_port.bigEndian
    }

    func next(until end: TimeInterval) throws -> (NearbySocket, UInt32) {
        try ready(Int32(POLLIN), until: end)
        let (raw, peer) = address(0, 0) { accept(fd, $0, $1) }
        return (try NearbySocket(accepted: raw), peer.sin_addr.s_addr.bigEndian)
    }

    func connectTo(_ target: UInt32, port: UInt16) throws {
        let (status, _) = address(target, port) { connect(fd, $0, $1.pointee) }
        if status == 0 { return }
        guard errno == EINPROGRESS else { throw DNError.unsupported }
        try ready(Int32(POLLOUT), until: ProcessInfo.processInfo.systemUptime + 5)
        var error: Int32 = 0
        var size = socklen_t(MemoryLayout<Int32>.size)
        guard getsockopt(fd, SOL_SOCKET, SO_ERROR, &error, &size) == 0, error == 0 else { throw DNError.unsupported }
    }

    func read(_ count: Int, seconds: TimeInterval) throws -> Data {
        let end = ProcessInfo.processInfo.systemUptime + seconds
        var data = Data(count: count)
        try data.withUnsafeMutableBytes { (bytes: UnsafeMutableRawBufferPointer) in
            var used = 0
            while used < count {
                try ready(Int32(POLLIN), until: end)
                let n = recv(fd, bytes.baseAddress!.advanced(by: used), count - used, 0)
                guard n > 0 else { throw DNError.invalidResponse }
                used += n
            }
        }
        return data
    }

    func write(_ data: Data) throws {
        let end = ProcessInfo.processInfo.systemUptime + 4
        #if canImport(Darwin)
        let flags: Int32 = 0
        #else
        let flags = Int32(MSG_NOSIGNAL)
        #endif
        try data.withUnsafeBytes { (bytes: UnsafeRawBufferPointer) in
            var used = 0
            while used < data.count {
                try ready(Int32(POLLOUT), until: end)
                let n = send(fd, bytes.baseAddress!.advanced(by: used), data.count - used, flags)
                guard n > 0 else { throw DNError.invalidResponse }
                used += n
            }
        }
    }
}
